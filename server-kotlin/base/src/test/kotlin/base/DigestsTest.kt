package base

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected values are what Python 3.14 answers. */
class DigestsTest {
    private fun hex(x: ByteArray) = binascii.hexlify(x).decodeToString()

    @Test
    fun hashes() {
        for (name in listOf("md4", "SHA256", "sha-1", "")) assertThrows(name, RuntimeException::class.java) { JavaDigest(name) }
        assertEquals(3421780262L, zlib.crc32(b("123456789")))
        assertEquals(3421780262L, zlib.crc32(b("6789"), zlib.crc32(b("12345"))))
        assertEquals(0L, zlib.crc32(b("")))
        assertEquals("508c5e8c327c14e2e1a72ba34eeb452f37458b209ed63a294d999b4c86675982", hashlib.blake2s(b("abc")).hexdigest())
        assertEquals("923c32ca", hex(hashlib.blake2s(b("x".repeat(200)), key = b("k".repeat(16)), digestSize = 4).digest()))
        assertEquals("69217a3079908094e11121d042354a7c1f55b6482ca1a51e1b250dfd1ed0eef9", hashlib.blake2s().hexdigest())
        assertEquals("6261823961032082d06481d16744068c51d8fed27b0d7acea2136131775effeb", hashlib.blake2s(b("y".repeat(64))).hexdigest())
        assertEquals("ba9fe8df6dd548662938a6a9bb2b95ca58bee4941d4a56b8cdddc23e6d9588e3bef984889fc09ef44766831795eca115b0a91b57570e6809a426ca8e87d16b2d", hex(hashlib.scrypt(b("1234"), salt = b("0123456789abcdef"), n = 16384, r = 8, p = 1)))
        assertEquals("77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442fcd0069ded0948f8326a753a0fc81f17e8d3e0fb2e0d3628cf35e20c38d18906", hex(hashlib.scrypt(b(""), b(""), 16, 1, 1)))
        assertEquals("fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b3731622eaf30d92e22a3886ff109279d9830dac727afb94a83ee6d8360cbdfa2cc0640", hex(hashlib.scrypt(b("password"), b("NaCl"), 1024, 8, 16)))
        assertEquals("2d93cbc1be167bcb1637a4a23cbff01a7878f0c50ee833954ea5221bb1b8c628", hmac.new(b("key"), b("msg"), hashlib::sha256).hexdigest())
        assertEquals("bd56a1782c2830e8abc6ed866a57a1230661e650b84c62f7ee3accc5fa5af491", hmac.new(b("k".repeat(100)), b("msg"), hashlib::sha256).hexdigest())
        assertEquals("a9993e364706816a", hashlib.sha1(b("abc"), usedforsecurity = false).hexdigest().cut(0, 16))
        assertEquals(43, secrets.tokenUrlsafe(32).length)
        assertEquals(36, uuid.uuid4().toString().length)
    }

    @Test
    fun base64_is_as_forgiving() {
        val cases =
            listOf(
                Triple("", "", ""), Triple("YQ==", "a", "a"), Triple("YQ", "!Incorrect padding", "!Incorrect padding"), Triple("YQ=", "!Incorrect padding", "!Incorrect padding"),
                Triple("YWI=", "ab", "ab"), Triple("Y W J j", "abc", "!Only base64 data is allowed"), Triple("YQ==YWJj", "a", "!Excess data after padding"),
                Triple("YQ===", "a", "!Excess data after padding"), Triple("=YWJj", "abc", "!Leading padding not allowed"), Triple("YW=Jj", "abc", "!Discontinuous padding not allowed"),
                Triple("YWJjY", "!Invalid base64-encoded string: number of data characters (5) cannot be 1 more than a multiple of 4", "!Invalid base64-encoded string: number of data characters (5) cannot be 1 more than a multiple of 4"),
                Triple("!!!!", "", "!Only base64 data is allowed"), Triple("YQ!!==", "a", "!Only base64 data is allowed"),
            )
        fun got(x: String, strict: Boolean) = try { base64.b64decode(x, validate = strict).decodeToString() } catch (e: binascii.Error) { "!" + e.message }
        for ((x, loose, strict) in cases) {
            assertEquals(x, loose, got(x, false))
            assertEquals(x, strict, got(x, true))
        }
        assertEquals("-vv8_f7_", base64.urlsafeB64encode(byteArrayOf(-6, -5, -4, -3, -2, -1)).decodeToString())
        assertArrayEquals(byteArrayOf(-5, -1, -65), base64.urlsafeB64decode("-_-_"))
        assertEquals("YWI=", base64.b64encode(b("ab")).decodeToString())
        assertThrows(ValueError::class.java) { base64.b64decode("é") }
    }

    @Test
    fun zlib_and_gzip() {
        assertEquals(907060870L, zlib.crc32(b("hello")))
        assertEquals(222957957L, zlib.crc32(b(" world"), zlib.crc32(b("hello"))))
        assertEquals("1f8b08000000000000ffcb48cdc9c9cf8013000bb4213e0f000000", hex(gzip.compress(b("hello".repeat(3)), 6, mtime = 0)))
        assertEquals("1f8b08000000000002ff", hex(gzip.compress(b("a"))).take(20))
        assertEquals("Error -3 while decompressing data: incorrect header check", assertThrows(zlib.error::class.java) { zlib.decompressobj().decompress(b("junk")) }.message)
        assertArrayEquals(b("onetwo"), gzip.decompress(gzip.compress(b("one")) + gzip.compress(b("two"))))
        assertThrows(EOFError::class.java) { gzip.decompress(gzip.compress(b("abc".repeat(100))).cut(0, -9)) }
        assertThrows(OSError::class.java) { gzip.decompress(b("no gzip")) }
        val plain = ByteArray(100_000) { (it % 7).toByte() }
        val packed = gzip.compress(plain) + b("more")
        // byte by byte in, a few at a time out
        val d = zlib.decompressobj(31)
        val out = java.io.ByteArrayOutputStream()
        var at = 0
        while (!d.eof) {
            val next = if (d.unconsumedTail.isNotEmpty()) d.unconsumedTail else packed.cut(at, at + 1).also { at += it.size }
            val piece = d.decompress(next, 1000)
            assertEquals(true, piece.size <= 1000)
            out.write(piece)
        }
        assertArrayEquals(plain, out.toByteArray())
        assertArrayEquals(plain, zlib.decompress(zlib.compress(plain)))
    }

    @Test
    fun the_same_numbers_from_the_same_seed() {
        var r = random.Random(7)
        assertEquals(listOf(2, 1, 3, 0, 0, 0), List(6) { r.randrange(4) })
        assertEquals(listOf(5, 9, 0, 8), List(4) { r.randrange(14) })
        assertEquals(0.21469818083566172, r.random(), 0.0)
        assertEquals(0.8757841701067515, r.uniform(0.85, 1.15), 0.0)
        assertEquals(-0.016152595196351333, r.gauss(0.0, 0.025), 1e-15)
        assertEquals(0.36492336116811636, r.gauss(0.0, 1.0), 1e-15)
        assertEquals(30, r.choice(listOf(10, 20, 30)))
        val a = MutableList(10) { it }
        r.shuffle(a)
        assertEquals(listOf(3, 9, 2, 8, 4, 5, 7, 1, 0, 6), a)
        assertEquals(listOf(6, 28, 5, 71, 17), r.sample((0 until 100).toList(), 5))
        assertEquals(listOf(9, 13, 4, 17, 3, 18, 29, 26, 21, 5), r.sample((0 until 30).toList(), 10))
        assertEquals(listOf(1, 3, 5), r.sample((0 until 10).toList(), 3))
        r = random.Random(1)
        assertEquals(0.13436424411240122, r.random(), 0.0)
        assertEquals(0.8444218515250481, random.Random(0).random(), 0.0)
        assertEquals(0.5043802970418443, random.Random((1L shl 40) + 5).random(), 0.0)
        assertEquals(0.23796462709189137, random.Random(-3).random(), 0.0)
    }

    @Test
    fun struct_array_math_statistics() {
        assertEquals("00010002000000030004", hex(struct.pack("!2HIH", 1, 2, 3, 4)))
        // the last is beyond a Long: its bits
        assertEquals(listOf(-14135L, 3402353869, -12593, 53457, 15191719982948407513uL.toLong()), struct.unpack(">hIhHQ", ByteArray(18) { (200 + it).toByte() }))
        assertEquals(listOf(515L, 1029, 1543, 2057, 2571, 3085), struct.unpackFrom("!6H", ByteArray(14) { it.toByte() }, 2))
        assertEquals("0100000000000000", hex(struct.pack("ii", 1, 0)))
        assertEquals("0080ff7f", hex(struct.pack("<hh", -32768, 32767)))
        assertEquals("0000001066747970", hex(struct.pack(">I4s", 16, b("ftyp"))))
        assertEquals("unpack requires a buffer of 2 bytes", assertThrows(struct.error::class.java) { struct.unpack(">H", b("a")) }.message)
        assertEquals("unpack_from requires a buffer of at least 3 bytes for unpacking 2 bytes at offset 1 (actual buffer size is 2)", assertThrows(struct.error::class.java) { struct.unpackFrom("!H", b("ab"), 1) }.message)
        assertEquals("'H' format requires 0 <= number <= 65535", assertThrows(struct.error::class.java) { struct.pack("H", 70000) }.message)
        assertEquals(256, struct.pack("256s", b("eth0")).size)
        assertEquals(listOf(1.0, 2.0), array("d", listOf(1, 2)))
        assertThrows(ValueError::class.java) { math.log10(0) }
        assertEquals(-2L, math.ceil(-2.5))
        assertEquals(135.0, math.degrees(math.atan2(1, -1)), 0.0)
        assertEquals(5.0, math.hypot(3, 4), 0.0)
        assertEquals(2.5, statistics.median(listOf(4, 1, 3, 2)), 0.0)
        assertThrows(statistics.StatisticsError::class.java) { statistics.median(emptyList<Double>()) }
    }

    private fun number(b: ByteArray, at: Int, n: Int): Long = (0 until n).fold(0L) { a, k -> a or ((b[at + k].toLong() and 255) shl 8 * k) }

    private fun put(b: ByteArray, at: Int, n: Int, x: Long) = (0 until n).forEach { b[at + it] = (x shr 8 * it).toByte() }

    /** Where the list at the end speaks of each file. */
    private fun listed(b: ByteArray): List<Int> = (0..b.size - 4).filter { number(b, it, 4) == 0x02014b50L }

    /** What `zipfile` says to archives that are damaged, or say of a file what it is not. All but two are Python's own answers. */
    @Test
    fun zip_that_is_damaged() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val archive = Path(tmp) / "a.zip"
            with_(zipfile.ZipFile(archive, "w", compression = zipfile.ZIP_DEFLATED)) { z ->
                z.writestr("a.txt", "abc".repeat(1000))
                z.writestr("b.txt", "hello", compressType = zipfile.ZIP_STORED)
            }
            val whole = archive.readBytes()
            val (a, b) = listed(whole)
            fun said(work: () -> Any?): String =
                try {
                    "${work()}"
                } catch (e: Throwable) {
                    "${traceback.typeName(e)}: ${e.message}"
                }
            fun says(read: String, test: String, name: String = "a.txt", change: (ByteArray) -> Unit) {
                val to = Path(tmp) / "changed.zip"
                to.writeBytes(whole.copyOf().also(change))
                assertEquals(read, said { with_(zipfile.ZipFile(to)) { z -> z.read(name).size } })
                assertEquals(read, said { with_(zipfile.ZipFile(to)) { z -> Path(z.extract(name, tmp)).stat().stSize } })
                assertEquals(test, said { with_(zipfile.ZipFile(to)) { z -> z.testzip() } })
            }
            fun more(at: Int, x: Int): (ByteArray) -> Unit = { put(it, at, 4, number(it, at, 4) + x) }
            val (sumA, sumB) = listOf("a.txt", "b.txt").map { "BadZipFile: Bad CRC-32 for file '$it'" }
            says("3000", "null") {}
            says("5", "null", "b.txt") {}
            // it holds more than it says
            says(sumA, "a.txt", change = more(a + 24, -1))
            says(sumB, "b.txt", "b.txt", more(b + 24, -1))
            // and the sum is that of as many as it says: Python gives these
            says(sumA, "a.txt") { put(it, a + 24, 4, 2999); put(it, a + 16, 4, zlib.crc32(b("abc".repeat(1000)).cut(0, -1))) }
            says(sumB, "b.txt", "b.txt") { put(it, b + 24, 4, 4); put(it, b + 16, 4, zlib.crc32(b("hell"))) }
            // it holds less than it says
            says("3000", "null", change = more(a + 24, 1))
            says("5", "null", "b.txt", more(b + 24, 1))
            // it is cut
            says(sumA, "a.txt", change = more(a + 20, -1))
            says(sumA, "a.txt") { put(it, a + 20, 4, number(it, a + 20, 4) / 2) }
            says(sumB, "b.txt", "b.txt", more(b + 20, -1))
            says("BadZipFile: File is not a zip file", "BadZipFile: File is not a zip file") { it.fill(0, it.size - 22) }
            says("BadZipFile: Overlapped entries: 'a.txt' (possible zip bomb)", "a.txt", change = more(a + 20, 1))
            says("BadZipFile: Overlapped entries: 'b.txt' (possible zip bomb)", "b.txt", "b.txt", more(b + 20, 1))
            // something in it is another
            says(sumA, "a.txt") { put(it, a + 16, 4, 5) }
            "error: Error -3 while decompressing data: invalid block type".let { e -> says(e, e) { it[35] = -1 } }
            says("BadZipFile: File name in directory 'a.txt' and header b'x.txt' differ.", "a.txt") { it[30] = 'x'.code.toByte() }
            says("BadZipFile: Bad magic number for file header", "a.txt") { it[0] = 0 }
            for ((at, x, e) in listOf(
                Triple(10, 99, "NotImplementedError: That compression method is not supported"), Triple(8, 1, "RuntimeError: File 'a.txt' is encrypted, password required for extraction"),
                Triple(8, 32, "NotImplementedError: compressed patched data (flag bit 5)"), Triple(8, 64, "NotImplementedError: strong encryption (flag bit 6)"),
            )) says(e, e) { put(it, a + at, 2, x.toLong()) }
        }
    }

    /**
     * 300 MB of zeros from file to file, both ways. In Java each class of tests has 700 MB at most, where as one array they do not fit; `NativeTest` looks at how much
     * it takes without Java.
     */
    @Test
    fun zip_of_a_large_file() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val (large, archive) = Path(tmp) / "large" to Path(tmp) / "a.zip"
            val size = 300_000_000L
            with_(open(large, "wb")) { it.truncate(size) }
            with_(zipfile.ZipFile(archive, "w", compression = zipfile.ZIP_DEFLATED)) { z ->
                z.write(large, "large")
                z.writestr("after", "x")
            }
            assertTrue("${archive.stat().stSize}", archive.stat().stSize in 200_000..400_000)
            with_(zipfile.ZipFile(archive)) { z ->
                assertEquals(size, z.getinfo("large").fileSize)
                assertEquals(0xf884c85bL, z.getinfo("large").CRC)
                assertEquals(null, z.testzip())
                assertEquals(size, Path(z.extract("large", Path(tmp) / "to")).stat().stSize)
                assertEquals("x", z.read("after").decode())
            }
            // it says that it has ten: no more is unpacked
            val changed = archive.readBytes()
            put(changed, listed(changed)[0] + 24, 4, 10)
            archive.writeBytes(changed)
            val began = time.monotonic()
            with_(zipfile.ZipFile(archive)) { z ->
                assertThrows(zipfile.BadZipFile::class.java) { z.read("large") }
                assertThrows(zipfile.BadZipFile::class.java) { z.extract("large", Path(tmp) / "to") }
                assertEquals("large", z.testzip())
                assertEquals("x", z.read("after").decode())
            }
            val took = time.monotonic() - began
            assertTrue("$took", took < 0.5)
            assertEquals(0L, (Path(tmp) / "to" / "large").stat().stSize)
        }
    }

    private fun python(program: String, vararg args: Any): String {
        val p = ProcessBuilder("python3", "-I", "-c", program, *args.map { it.toString() }.toTypedArray()).redirectErrorStream(true).start()
        val said = p.inputStream.readBytes().decodeToString().trim()
        assertEquals(said, 0, p.waitFor())
        return said
    }

    /** The form for files and archives of more than 2 GB, with a limit of 1,000 bytes in their place: each of the two reads what the other one wrote. */
    @Test
    fun zip_with_large_numbers() {
        val limit = zipfile.ZIP64_LIMIT
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val (ours, theirs) = Path(tmp) / "ours.zip" to Path(tmp) / "theirs.zip"
            val noise = ByteArray(5000) { (it * 7919 % 251).toByte() }
            (Path(tmp) / "noise").writeBytes(noise)
            zipfile.ZIP64_LIMIT = 1000
            try {
                with_(zipfile.ZipFile(ours, "w", compression = zipfile.ZIP_DEFLATED)) { z ->
                    z.writestr("first", "1")
                    z.write(Path(tmp) / "noise", "packed")
                    z.write(Path(tmp) / "noise", "as it is", compressType = zipfile.ZIP_STORED)
                    z.writestr("nearly", ByteArray(980))
                    z.writestr("last", "2")
                    assertThrows(zipfile.LargeZipFile::class.java) {
                        z.write(Path("/dev/zero"), "never ends")
                    }
                }
            } finally {
                zipfile.ZIP64_LIMIT = limit
            }
            val names = listOf("first", "packed", "as it is", "nearly", "last")
            fun look(archive: Path) = with_(zipfile.ZipFile(archive)) { z ->
                assertEquals(names, z.namelist().take(5))
                assertEquals(listOf(1L, 5000L, 5000L, 980L, 1L), names.map { z.getinfo(it).fileSize })
                for (n in listOf("packed", "as it is")) assertTrue(z.read(n).contentEquals(noise))
                assertEquals("1" to "2", z.read("first").decode() to z.read("last").decode())
                for (n in names) assertEquals(z.getinfo(n).fileSize, Path(z.extract(n, Path(tmp) / "to")).stat().stSize)
            }
            look(ours)
            val reads = "import sys, zipfile; z = zipfile.ZipFile(sys.argv[1]); n = z.namelist()[:5]; print(n == ['first', 'packed', 'as it is', 'nearly', 'last'], " +
                "z.read('packed') == z.read('as it is') == open(sys.argv[2], 'rb').read(), [z.getinfo(x).file_size for x in n], len(z.read('last')))"
            assertEquals("True True [1, 5000, 5000, 980, 1] 1", python(reads, ours, Path(tmp) / "noise"))
            val writes = "import sys, zipfile; zipfile.ZIP64_LIMIT = 1000; z = zipfile.ZipFile(sys.argv[1], 'w', zipfile.ZIP_DEFLATED); z.writestr('first', '1'); z.write(sys.argv[2], 'packed'); " +
                "z.write(sys.argv[2], 'as it is', zipfile.ZIP_STORED); z.writestr('nearly', bytes(980)); z.writestr('last', '2'); z.close()"
            python(writes, theirs, Path(tmp) / "noise")
            look(theirs)
            // behind something else, as Python reads it too
            val moved = Path(tmp) / "moved.zip"
            moved.writeBytes(ByteArray(300) + theirs.readBytes())
            look(moved)
            // more files than two bytes can count
            val many = Path(tmp) / "many.zip"
            python("import sys, zipfile; z = zipfile.ZipFile(sys.argv[1], 'w'); [z.writestr(str(n), b'') for n in range(66000)]; z.close()", many)
            with_(zipfile.ZipFile(many)) { z -> assertEquals(66000 to "65999", z.namelist().size to z.namelist().last()) }
            with_(zipfile.ZipFile(many, "w")) { z -> for (n in 0 until 66000) z.writestr("$n", "") }
            assertEquals("66000 65999", python("import sys, zipfile; n = zipfile.ZipFile(sys.argv[1]).namelist(); print(len(n), n[-1])", many))
            // each number of a file as large as a number can be: the size, the packed size, the place
            val last = theirs.readBytes()
            for ((name, which) in listOf("packed" to 0, "packed" to 1, "last" to 0)) {
                val changed = last.copyOf()
                val entry = listed(changed)[names.indexOf(name)]
                val extra = entry + 46 + name.length + 4 + 8 * which
                for (k in 0 until 8) changed[extra + k] = if (k == 7) 0x7f else 0xff.toByte()
                moved.writeBytes(changed)
                assertThrows("$name $which", zipfile.BadZipFile::class.java) { zipfile.ZipFile(moved) }
            }
            // cut, or with numbers that cannot be
            val whole = theirs.readBytes()
            for (at in listOf(whole.size - 22 - 76 + 40, whole.size - 22 - 76 + 48)) {
                for (b in listOf(0x7f, 0xff)) {
                    val changed = whole.copyOf()
                    changed[at + 7] = b.toByte()
                    moved.writeBytes(changed)
                    assertThrows(zipfile.BadZipFile::class.java) { zipfile.ZipFile(moved) }
                }
            }
        }
    }

    /** Empty files and folders, and a file that is not there, which leaves the archive as it was. */
    @Test
    fun zip_of_nothing() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val archive = Path(tmp) / "a.zip"
            with_(zipfile.ZipFile(archive, "w")) { z ->
                assertThrows(OSError::class.java) { z.write(Path(tmp) / "none") }
                z.writestr("empty", "")
                z.writestr("one", "1", compressType = zipfile.ZIP_DEFLATED)
                (Path(tmp) / "folder").mkdir()
                z.write(Path(tmp) / "folder", "folder")
            }
            with_(zipfile.ZipFile(archive)) { z ->
                assertEquals(listOf("empty", "one", "folder/"), z.namelist())
                assertEquals(null, z.testzip())
                assertEquals(0 to "1", z.read("empty").size to z.read("one").decode())
                z.extractall(Path(tmp) / "to")
                assertTrue((Path(tmp) / "to" / "folder").isDir())
            }
        }
    }

    @Test
    fun zip_and_wave() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val archive = Path(tmp) / "a.zip"
            with_(zipfile.ZipFile(archive, "w", compression = zipfile.ZIP_DEFLATED, strictTimestamps = false)) { z ->
                val one = Path(tmp) / "é.txt"
                one.writeText("abc".repeat(100))
                os.utime(one, 0 to 0)
                z.write(one, "in/é.txt")
                val about = zipfile.ZipInfo("manifest.json", listOf(2026, 1, 2, 3, 4, 6))
                about.externalAttr = 384 shl 16
                z.writestr(about, "{}", compressType = zipfile.ZIP_DEFLATED)
                z.writestr("../../out", "x")
            }
            with_(zipfile.ZipFile(archive)) { z ->
                assertEquals(listOf("in/é.txt", "manifest.json", "../../out"), z.namelist())
                assertEquals("{}", z.read("manifest.json").decodeToString())
                assertEquals(listOf(2026, 1, 2, 3, 4, 6), z.getinfo("manifest.json").dateTime)
                assertEquals(null, z.testzip())
                z.extractall(Path(tmp) / "to")
                assertEquals("x", (Path(tmp) / "to" / "out").readText())
                assertEquals(300, (Path(tmp) / "to" / "in" / "é.txt").stat().stSize.toInt())
                assertThrows(KeyError::class.java) { z.read("none") }
            }
            // Python reads it
            val python = ProcessBuilder("python3", "-I", "-c", "import sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); assert z.testzip() is None; print(ascii(z.namelist()), z.getinfo('manifest.json').external_attr >> 16)", archive.toString()).redirectErrorStream(true).start()
            val said = python.inputStream.readBytes().decodeToString()
            val status = python.waitFor()
            assertEquals("['in/\\xe9.txt', 'manifest.json', '../../out'] 384", said.trim())
            assertEquals(0, status)
            (Path(tmp) / "bad").writeText("not a zip")
            assertThrows(zipfile.BadZipFile::class.java) { zipfile.ZipFile(Path(tmp) / "bad") }
            val sound = Path(tmp) / "s.wav"
            with_(wave.open(sound, "wb")) { w ->
                w.setnchannels(2)
                w.setsampwidth(2)
                w.setframerate(8000)
                w.writeframes(ByteArray(400))
            }
            assertEquals(444L, sound.stat().stSize)
            with_(wave.open(sound)) { w ->
                assertEquals(Triple(2, 2, 8000), Triple(w.getnchannels(), w.getsampwidth(), w.getframerate()))
                assertEquals(100, w.getnframes())
                assertEquals(400, w.readframes(w.getnframes()).size)
            }
        }
    }
}
