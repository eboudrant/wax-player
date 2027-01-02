package server

import base.*

/**
 * wax-player: cover art
 * Album art comes from a folder image or the first track's embedded picture, is resized with ffmpeg to JPEG thumbnails,
 * and is stored under a content hash: data/art/<hash>-<size>.jpg. The Evo and StreamMagic cache art by URL, so a
 * changed image must get a new URL (docs/PLAN.md, Phase 0 findings). */
object art {
    // Preferred folder image names, before "any image in the folder" (CD rips often use "Artist - Album.jpg")
    val FOLDER_NAMES = listOf("folder", "cover", "front", "album", "albumart")

    fun findFolderImage(folder: Path): Path? {
        var images: List<Path>
        try {
            images = folder.iterdir().filter { p -> p.suffix.lower() in config.IMAGE_EXTENSIONS && !libraries.hidden(p.name) && libraries.readable(p.name) }
        } catch (e: OSError) {
            return null
        }
        if (images.isEmpty()) {
            return null
        }
        for (name in FOLDER_NAMES) {
            for (p in images) {
                if (p.stem.lower() == name) {
                    return p
                }
            }
        }

        fun size(p: Path): Long {
            try {
                return p.stat().stSize
            } catch (e: OSError) {
                return -1  // gone or unreadable since the listing
            }
        }

        return images.maxBy { size(it) }
    }

    /** Write every size of src's art; return the content hash, or '' if src has no usable picture. */
    fun makeThumbnails(src: Path, fmt: String = "", maxPixels: Int = 0): String {
        val largest = media.jpeg(src, config.ART_SIZES.max(), fmt, maxPixels)
        if (largest == null || largest.isEmpty()) {
            return ""
        }
        val digest = hashlib.sha1(largest, usedforsecurity = false).hexdigest().cut(0, 16)  // a file name, not a security hash
        for (size in config.ART_SIZES) {
            val dest = config.ART_DIR / "$digest-$size.jpg"
            if (dest.exists()) {
                continue
            }
            val data = if (size == config.ART_SIZES.max()) largest else media.jpeg(src, size, fmt, maxPixels)
            if (data != null && data.isNotEmpty()) {
                // unique temp name: two albums can share one image and be processed at the same time
                val tmp = dest.withName(".${dest.name}.${os.getpid()}.${threading.getIdent()}.tmp")
                tmp.writeBytes(data)
                tmp.replace(dest)
            }
        }
        return digest
    }

    /** Resolve a served art file name ('<hash>-<size>.jpg') safely inside ART_DIR. */
    fun artPath(name: String): Path? {
        val stem = if (name.endsWith(".jpg")) name.cut(0, -4) else ""
        val (digest, _, size) = stem.partition("-")
        if (!(digest.isalnum() && len(digest) == 16 && size.isdigit() && size.trimStart('0').length <= 9 && int(size) in config.ART_SIZES)) {
            return null
        }
        val p = config.ART_DIR / "$digest-$size.jpg"
        return if (p.isFile()) p else null
    }
}
