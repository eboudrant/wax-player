/** Which picture of a folder is an album's cover, and which file of art/ a request may have (server/art.py). */
package test_art

import base.*
import org.junit.Test
import server.*
import testing.*

open class Base : TestCase() {
    lateinit var root: Path
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        val p = patcher(config, "ART_DIR", root)
        p.start()
        addCleanup { p.stop() }
    }

    fun make(vararg names: String, size: Int = 1) {
        for (name in names) {
            (root / name).writeBytes(ByteArray(size) { 'x'.code.toByte() })
        }
    }
}


class FolderImageTest : Base() {
    @Test fun test_the_usual_names_first_then_the_largest() {
        assertIsNone(art.findFolderImage(root))
        make("notes.txt", "._cover.jpg", ".hidden.png")
        assertIsNone(art.findFolderImage(root), "no picture that anybody sees")
        make("a.jpg", size = 5)
        make("b.jpg", size = 50)
        assertEqual(art.findFolderImage(root)!!.name, "b.jpg")
        make("Front.JPG", "Folder.png")
        assertEqual(art.findFolderImage(root)!!.name, "Folder.png")
    }

    @Test fun test_a_folder_or_a_picture_that_went() {
        assertIsNone(art.findFolderImage(root / "gone"))
        make("a.jpg", size = 5)
        make("b.jpg", size = 50)
        val real = original(Path::class, "stat")

        fun stat(p: Path, followSymlinks: Boolean): Any? {
            if (p.name == "b.jpg") {
                throw OSError("gone")
            }
            return real(p, followSymlinks)
        }

        patch(Path::class, "stat", ::stat) {
            assertEqual(art.findFolderImage(root)!!.name, "a.jpg")
        }
    }

    @Test fun test_a_name_that_is_no_text_is_passed_over() {
        make("a.jpg")
        patch(libraries, "readable", returnValue = false) {
            assertIsNone(art.findFolderImage(root))
        }
    }
}


class ServedTest : Base() {
    @Test fun test_only_a_picture_of_ours_by_its_own_name() {
        val digest = "0123456789abcdef"
        val size = config.ART_SIZES[0]
        make("$digest-${s(size)}.jpg", "secret-1.jpg", "$digest-7.jpg")
        assertEqual(art.artPath("$digest-${s(size)}.jpg"), root / "$digest-${s(size)}.jpg")
        for (name in listOf(
            "$digest-${s(size)}",
            "$digest-${s(size)}.png",
            "$digest-7.jpg",
            "${digest.cut(0, -1)}-${s(size)}.jpg",
            "${digest.cut(0, -1)}/-${s(size)}.jpg",
            "../${digest.cut(3)}-${s(size)}.jpg",
            "$digest-x.jpg",
            "${s("f".repeat(16))}-${s(size)}.jpg",
        )) {
            assertIsNone(art.artPath(name), name)
        }
    }
}


class ThumbnailTest : Base() {
    @Test fun test_every_size_once_and_none_of_a_file_without_a_picture() {
        val biggest = config.ART_SIZES.max()
        patch(media, "jpeg", returnValue = null) {
            assertEqual(art.makeThumbnails(Path("a")), "")
        }
        assertEqual(root.iterdir().toMutableList(), listOf<Any?>())
        var digest: Any? = null
        patch(media, "jpeg", sideEffect = every { a -> b("${a[1]}") }) { jpeg ->
            digest = art.makeThumbnails(Path("a"))
            assertEqual(
                root.iterdir().map { p -> Pair(p.name, p.readBytes()) }.sortedBy { it.first },
                config.ART_SIZES.map { n -> Pair("$digest-$n.jpg", b("$n")) }.sortedBy { it.first },
            )
            jpeg.resetMock()
            art.makeThumbnails(Path("a"))
            assertEqual(jpeg.callCount, 1, "what is there is not made again")
        }
        for (p in root.iterdir()) {
            p.unlink()
        }
        patch(media, "jpeg", sideEffect = every { a -> if (eq(a[1], biggest)) b("big") else null }) {
            digest = art.makeThumbnails(Path("a"))
        }
        assertEqual(root.iterdir().map { p -> p.name }, listOf("$digest-${s(biggest)}.jpg"), "a size that fails leaves no empty file")
    }
}
