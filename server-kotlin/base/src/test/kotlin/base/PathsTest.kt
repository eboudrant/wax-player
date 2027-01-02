package base

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected values are what Python 3.14 answers. */
class PathsTest {
    @Test
    fun the_text_of_a_path() {
        assertEquals("a/b/c", str(Path("a//b/./c/")))
        assertEquals("//a", str(Path("//a")))
        assertEquals("/a", str(Path("///a")))
        assertEquals(".", str(Path("")))
        assertEquals("/x", str(Path("a") / "/x"))
        val p = Path("/m/Ada/disc.1.tar.gz")
        assertEquals(listOf("disc.1.tar.gz", "disc.1.tar", ".gz"), listOf(p.name, p.stem, p.suffix))
        assertEquals(listOf("/", "m", "Ada", "disc.1.tar.gz"), p.parts)
        assertEquals(listOf("/m/Ada", "/m", "/"), p.parents.map { str(it) })
        assertEquals("", Path(".hidden").suffix)
        assertEquals(".", str(Path("a").parent))
        assertEquals("Ada/disc.1.tar.gz", p.relativeTo("/m").asPosix())
        assertEquals(false, p.isRelativeTo("/m/A"))
        assertThrows(ValueError::class.java) { p.relativeTo("/other") }
        assertEquals("/m/Ada/x", str(p.withName("x")))
        assertEquals("a.part", str(Path("a.m4a").withSuffix(".part")))
        assertEquals(listOf("a", "a/b", "a-b"), listOf(Path("a-b"), Path("a/b"), Path("a")).sorted().map { str(it) })
        assertEquals(Path("a/b"), Path("a") / "b")
        assertEquals("b/c", os.path.normpath("a/../b/./c"))
        assertEquals("/a", os.path.dirname("/a/b"))
        assertEquals("x/y", os.path.join("x", "y"))
    }

    @Test
    fun files_and_folders() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val root = Path(tmp).resolve()
            (root / "a" / "b").mkdir(parents = true)
            assertThrows(FileExistsError::class.java) { (root / "a").mkdir() }
            (root / "a").mkdir(existOk = true)
            assertEquals(2, assertThrows(FileNotFoundError::class.java) { (root / "no" / "x").writeText("") }.errno)
            val f = root / "a" / "é.txt"
            f.writeText("one\ntwo\n")
            (root / "a" / "b" / "c.txt").writeBytes(b("c"))
            (root / "a" / ".h.txt").touch()
            assertEquals("one\ntwo\n", f.readText())
            assertEquals(listOf(".h.txt", "é.txt"), (root / "a").glob("*.txt").map { it.name }.sorted())
            assertEquals(listOf("a/.h.txt", "a/b/c.txt", "a/é.txt"), root.rglob("*.txt").sorted().map { str(it.relativeTo(root)) })
            assertEquals(listOf("c.txt"), root.glob("*/*/*.txt").map { it.name })
            assertEquals(3, root.rglob("*").count { !it.isDir() })
            assertEquals(emptyList<Path>(), (root / "no").glob("*"))
            assertThrows(IsADirectoryError::class.java) { root.readBytes() }
            assertThrows(NotADirectoryError::class.java) { (f / "x").readBytes() }
            assertEquals(39 + 27 * (if (System.getProperty("os.name").startsWith("Mac")) 1 else 0), assertThrows(OSError::class.java) { (root / "a").rmdir() }.errno)
            os.utime(f, 1_000_000_000.5 to 1_000_000_001.25)
            val st = f.stat()
            assertEquals(1_000_000_001.25, st.stMtime, 0.0)
            assertEquals(1_000_000_001_250_000_000, st.stMtimeNs)
            assertEquals(8L, st.stSize)
            assertEquals(true, stat.S_ISREG(st.stMode))
            f.chmod(384)
            assertEquals(384, stat.S_IMODE(f.stat().stMode))
            val link = root / "link"
            link.symlinkTo(root / "a")
            assertEquals(true, link.isSymlink() && link.isDir())
            assertEquals(str(root / "a" / "é.txt"), str((link / "é.txt").resolve()))
            assertEquals(str(root / "a" / "no"), str((root / "link" / "b" / ".." / "no").resolve()))
            val moved = f.replace(root / "moved")
            assertEquals(false to true, f.exists() to moved.exists())
            f.unlink(missingOk = true)
            assertThrows(FileNotFoundError::class.java) { f.unlink() }
            val walked = os.walk(root).map { (at, dirs, files) -> "${Path(at).relativeTo(root)}:${dirs.sorted()}:${files.sorted()}" }.toList()
            assertEquals(".:[a, link]:[moved]", walked.first())
            shutil.copytree(root / "a", root / "copy")
            assertEquals("c", (root / "copy" / "b" / "c.txt").readText())
            shutil.move(root / "moved", root / "copy")
            assertEquals(true, (root / "copy" / "moved").isFile())
            shutil.rmtree(root / "copy")
            assertEquals(false, (root / "copy").exists())
            shutil.rmtree(root / "copy", ignoreErrors = true)
            assertThrows(FileNotFoundError::class.java) { shutil.rmtree(root / "copy") }
            assertEquals(true, shutil.diskUsage(root).free > 0)
            assertEquals("/bin/sh", shutil.which("sh", "/nowhere:/bin"))
        }
    }

    @Test
    fun open_files() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val at = os.path.join(tmp, "f")
            val fd = os.open(at, os.O_WRONLY or os.O_CREAT or os.O_EXCL, 384)
            with_(os.fdopen(fd, "w")) {
                it.write("a\nbé\n")
                os.fsync(it.fileno())
            }
            assertThrows(FileExistsError::class.java) { os.open(at, os.O_WRONLY or os.O_CREAT or os.O_EXCL) }
            val link = os.path.join(tmp, "link")
            os.symlink(at, link)
            os.close(os.open(link, os.O_RDONLY))
            assertThrows(OSError::class.java) { os.open(link, os.O_RDONLY or os.O_NOFOLLOW) }
            os.close(os.open(at, os.O_RDONLY or os.O_NOFOLLOW or os.O_NONBLOCK))
            with_(open(at, "rb")) { f ->
                assertArrayEquals(b("a\n"), f.readline())
                assertEquals(2L, f.tell())
                assertEquals(listOf("bé\n"), f.map { it.decode() })
                assertEquals(6L, f.seek(0, io.SEEK_END))
                f.seek(1)
                assertArrayEquals(b("\nb"), f.read(2))
                assertThrows(OSError::class.java) { f.write(b("x")) }
                // another file takes its name: what is open stays what it was
                val mine = os.fstat(f.fileno())
                Path(at).writeText("")
                assertEquals(0L, os.fstat(f.fileno()).stSize)
                Path(tmp, "g").writeText("123456789")
                os.replace(os.path.join(tmp, "g"), at)
                val now = os.fstat(f.fileno())
                assertEquals(mine.stIno to 0L, now.stIno to now.stSize)
            }
            with_(open(at, "ab", buffering = 0)) { f ->
                assertEquals(9L, f.tell())
                f.write(b("x"))
            }
            with_(open(at, "r+b")) { f ->
                f.truncate(3)
                assertArrayEquals(b("123"), f.read())
            }
            val (r, w) = os.pipe()
            os.write(w, b("hi"))
            assertArrayEquals(b("hi"), os.read(r, 10))
            os.close(r)
            os.close(w)
            assertEquals(9, assertThrows(OSError::class.java) { os.close(w) }.errno)
            val (n, name) = tempfile.mkstemp(suffix = ".img", dir = tmp)
            os.close(n)
            assertEquals(true, name.endsWith(".img") && os.stat(name).stMode and 511 == 384)
        }
    }

    /** As much as is there, however much is asked for, and from wherever it begins. */
    @Test
    fun reading_any_part_of_a_file() {
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val p = Path(tmp) / "x"
            for (size in listOf(0, 1, 9, 8191, 8192, 8193, 65536, 65537, 300_000)) {
                val all = ByteArray(size) { if (it % 100 == 99) 10 else (it * 7 % 90 + 32).toByte() }
                p.writeBytes(all)
                assertArrayEquals(all, p.readBytes())
                for (from in listOf(0, 5, size).filter { it <= size }) for (n in listOf(-1, 0, 1, 8192, 65536, 65537, 1_000_000, Int.MAX_VALUE)) for (line in listOf(false, true)) {
                    with_(p.open("rb")) { f ->
                        f.seek(from.toLong())
                        var at = minOf(from, size)
                        if (line) at += f.readline().size
                        val end = if (n < 0) size else minOf(size.toLong(), at.toLong() + n).toInt()
                        assertArrayEquals("$size from $at, $n", all.copyOfRange(at, end), f.read(n))
                        assertEquals(end.toLong(), f.tell())
                        assertArrayEquals(all.copyOfRange(end, size), f.read())
                    }
                }
            }
            with_(p.open("rb")) { f -> // it grows while it is read, and another one takes its name
                f.read(10)
                assertEquals(300_000L, os.fstat(f.fileno()).stSize)
                with_(p.open("ab")) { it.write(b("more")) }
                assertEquals(300_004L, os.fstat(f.fileno()).stSize)
                assertEquals(299_994, f.read().size)
            }
        }
        assertEquals(listOf(false, false, false, false), listOf(Path("/nowhere/x").exists(), Path("a\u0000b").exists(), Path("/").isFile(), os.path.islink("/nowhere")))
        assertEquals(listOf(true, true, "/nowhere/b"), listOf(Path("/").exists(), os.path.isdir("/"), str(Path("/nowhere/a/../b").resolve())))
        for (strict in listOf(false, true)) assertThrows(ValueError::class.java) { Path("/a\u0000b").resolve(strict) }
        assertThrows(ValueError::class.java) { Path("/nowhere/a\u0000b").resolve() }
        assertThrows(ValueError::class.java) { os.path.realpath("a\u0000b") }
        assertEquals("[Errno 2] No such file or directory: '/nowhere/x'", assertThrows(FileNotFoundError::class.java) { Path("/nowhere/x").stat() }.message)
    }

    @Test
    fun names_that_are_no_utf8_and_memory_files() {
        val raw = byteArrayOf(97, -1, -61, -87, -19, -96, -128)
        val text = fs.fsdecode(raw)
        assertEquals("a\udcffé\udced\udca0\udc80", text)
        assertArrayEquals(raw, fs.fsencode(text))
        val s = io.StringIO()
        s.write("a\nb")
        s.seek(0)
        assertEquals("a\n" to "b", s.readline() to s.read())
        val bytes = io.BytesIO(b("abc"))
        bytes.seek(1)
        bytes.write(b("XYZ"))
        assertArrayEquals(b("aXYZ"), bytes.getvalue())
        assertEquals(3, os.getloadavg().toList().size)
        assertEquals(true, os.getuid() >= 0 && os.cpuCount() > 0)
    }

    /** Names that are not there, links among them, and a path of very many parts: as Python has them. */
    @Test
    fun real_places() {
        val at = Path(tempfile.mkdtemp()).resolve()
        try {
            (at / "a/b").mkdir(parents = true)
            os.symlink("a/b", at / "short")
            os.symlink("$at/a", at / "whole")
            os.symlink("nothing/../a", at / "odd")
            os.symlink("round", at / "round")
            for ((given, real) in listOf(
                "short/x" to "a/b/x", "short/.." to "a", "whole/b/../c" to "a/c", "odd/b" to "a/b", "none/../short" to "a/b", "none/x/../../whole/none/../b" to "a/b",
                "none/short/../../short/." to "a/b", "none//x/" to "none/x",
            )) assertEquals(given, "$at/$real", os.path.realpath("$at/$given"))
            assertTrue(os.path.realpath(at / "round/x").endsWith("/round/x"))
            assertEquals("/", os.path.realpath("/../.."))
            val began = time.monotonic()
            val long = "/x".repeat(100_000)
            assertEquals("$at$long", os.path.realpath("$at$long"))
            assertEquals("$at/a", os.path.realpath("$at$long" + "/..".repeat(100_000) + "/a"))
            assertEquals(null, (at / long.drop(1)).resolve().let { if (it.isFile()) it else null })
            assertTrue("a part more costs no more than the one before", time.monotonic() - began < 2)
        } finally {
            shutil.rmtree(at)
        }
    }
}
