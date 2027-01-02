package server

import base.*

/** One colour for each cover, for a client that gives what plays a hint of it: "#rrggbb", or "" for a cover without one
 * (black and white, nearly black). The API says null while it is not known.
 *
 * It is the hue that most of the coloured part of the picture has, paler when the cover has many hues. It is found once for a cover, the
 * first time its album plays or is opened, and kept in library.db under the picture's hash: a new cover has a new hash. What a client
 * makes of it, with its theme's own colours, is in static/js/cover-colors.js and shared/cases/cover-colors.json. */
object covercolors {
    val log = logging.getLogger("wax.covercolors")

    val SIDE = 32  // pixels: a cover this small has all its colours, and costs nothing to read
    val GRAY = 0.03  // chroma (OKLCH) under which a pixel has no colour to speak of
    val BLACK = 0.18  // and the lightness
    val LEAST = 0.04  // the part of the picture that must have a colour
    val VIVID = 0.16  // a pixel more colourful than this counts no more for it

    val _LINEAR = (0 until 256).map { c -> if (truediv(c, 255) <= 0.04045) truediv(c, 255) / 12.92 else pow((truediv(c, 255) + 0.055) / 1.055, 2.4) }

    var AGAIN = 600  // seconds before a picture that could not be read is tried again: what plays is asked for every second

    var _tried: MutableMap<String, Double> = mutableMapOf()  // when each was last asked for
    var _waiting: MutableList<String> = mutableListOf()  // one after the other: a client may open every album in a row
    var _working = false
    val _lock = threading.Lock()

    fun _oklab(r: Int, g: Int, b: Int): Triple<Double, Double, Double> {
        val (r, g, b) = Triple(_LINEAR[r], _LINEAR[g], _LINEAR[b])
        val long = pow(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b, truediv(1, 3))
        val mid = pow(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b, truediv(1, 3))
        val short = pow(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b, truediv(1, 3))
        return Triple(
            0.2104542553 * long + 0.7936177850 * mid - 0.0040720468 * short,
            1.9779984951 * long - 2.4285922050 * mid + 0.4505937099 * short,
            0.0259040371 * long + 0.7827717662 * mid - 0.8086757660 * short,
        )
    }

    fun _hex(light: Double, a: Double, b: Double): String {
        val (long, mid, short) = Triple(
            pow(light + 0.3963377774 * a + 0.2158037573 * b, 3),
            pow(light - 0.1055613458 * a - 0.0638541728 * b, 3),
            pow(light - 0.0894841775 * a - 1.2914855480 * b, 3),
        )
        val rgb = Triple(
            4.0767416621 * long - 3.3077115913 * mid + 0.2309699292 * short,
            -1.2684380046 * long + 2.6097574011 * mid - 0.3413193965 * short,
            -0.0041960863 * long - 0.7034186147 * mid + 1.7076147010 * short,
        )
        val out = mutableListOf<Int>()
        for (v in rgb.toList()) {
            val c = minOf(1.0, maxOf(0.0, v))
            out.add(round(255 * (if (c <= 0.0031308) 12.92 * c else 1.055 * pow(c, 1 / 2.4) - 0.055)).toInt())
        }
        return "#" + out.joinToString("") { f(it, "02x") }
    }

    /** The colour of a picture, from its pixels one after the other (three bytes each). */
    fun ofPixels(rgb: ByteArray): String {
        val count = rgb.size.floorDiv(3)
        if (count == 0) {
            return ""
        }
        val bins = (0 until 36).map { _ -> mutableListOf(0.0, 0.0, 0.0, 0.0) }  // ten degrees of hue each: weight, and lightness, a and b times it
        var coloured = 0
        for (i in 0 until count * 3 step 3) {
            val (light, a, b) = _oklab(rgb.at(i), rgb.at(i + 1), rgb.at(i + 2))
            val chroma = math.hypot(a, b)
            if (chroma < GRAY || light < BLACK) {
                continue
            }
            val weight = minOf(chroma, VIVID)
            val into = bins[int(truediv(math.degrees(math.atan2(b, a)).mod(360.0), 10)).mod(36)]
            for ((k, v) in listOf(1.0, light, a, b).withIndex()) {
                into[k] += weight * v
            }
            coloured += 1
        }
        if (truediv(coloured, count) < LEAST) {
            return ""
        }

        fun around(i: Int, k: Int): Double {  // neighbours are the same colour to the eye
            return listOf(-2, -1, 0, 1, 2).sumOf { d -> bins[(i + d).mod(36)][k] }
        }

        val best = (0 until 36).maxBy { i -> around(i, 0) }
        val weight = around(best, 0)
        val one = minOf(1.0, weight / bins.sumOf { b -> b[0] } / 0.6)  // a cover of many hues: a paler one
        return _hex(truediv(around(best, 1), weight), truediv(around(best, 2), weight) * one, truediv(around(best, 3), weight) * one)
    }

    fun _pixels(digest: String): ByteArray {
        return media.pixels(config.ART_DIR / "$digest-${config.ART_SIZES.min()}.jpg", SIDE)
    }

    /** Finds a cover's colour and keeps it. A picture that cannot be read keeps nothing: it is tried again later. */
    fun find(digest: String): String {
        val pixels = _pixels(digest)
        if (pixels.isEmpty()) {
            return ""
        }
        val color = ofPixels(pixels)
        with_(database.lock()) {
            val c = database.conn()
            c.execute("INSERT OR REPLACE INTO cover_colors (art_hash, color) VALUES (?, ?)", digest, color)
            c.commit()
        }
        return color
    }

    /** The colour of a picture that is no album's; None: nobody looked for it yet. */
    fun known(digest: String): String? {
        val rows = database.query("SELECT color FROM cover_colors WHERE art_hash = ?", digest)
        return if (rows.isNotEmpty()) rows[0].strOrNull("color") else null
    }

    /** Finds it in the background: who asks what plays does not wait, the colour is in one of the next answers. */
    fun soon(digest: String) {
        val now = time.monotonic()
        _lock.hold {
            if (digest.isEmpty() || now - _tried.get(digest, -math.inf) < AGAIN) {
                return
            }
            _tried[digest] = now
            _waiting.add(digest)
            if (_working) {
                return
            }
            _working = true
        }
        threading.Thread(target = { _work() }, name = "cover-color", daemon = true).start()
    }

    fun _work() {
        while (true) {
            var digest = ""
            _lock.hold {
                if (_waiting.isEmpty()) {
                    _working = false
                    return
                }
                digest = _waiting.removeAt(0)
            }
            try {
                find(digest)
            } catch (e: sqlite3.Error) {  // the disk is full, say: the next ones are still tried
                log.warning("A cover's colour could not be kept: %s", e)
            }
        }
    }
}
