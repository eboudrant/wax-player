package server

import base.*

/** What a music file says about itself, read by Python alone, for a program that has no ffprobe (server/media.py, `by`): FLAC, MP3, M4A, WAV and
 * AIFF. The answer has the shape of ffprobe's, so that tags.parse_probe stays as it is, and the picture inside comes as it is, never opened here.
 *
 * A stranger may have made the file. Each size that it names is looked at before that much is read or kept (MOST), and there is an end to the bytes,
 * the pieces and the time of one file (_File). It is only read, by the name we have, and what is wrong with it is `No`, nothing else. */
object tagread {
    var MOST = 20_000_000  // bytes of one piece: a picture is the largest that is wanted
    val INDEX = 40_000_000  // of an M4A: its table of all pieces, and the picture
    var ALL = 64_000_000  // of one file, all that is read
    val PIECES = 50_000  // looked at in one file
    var SECONDS = 5.0  // for one file
    var LONGEST = 360_000.0  // seconds of sound that one may say it has
    var TEXT = 100_000
    val GENRES: Map<Int, String> = (
                "Blues,Classic Rock,Country,Dance,Disco,Funk,Grunge,Hip-Hop,Jazz,Metal,New Age,Oldies,Other,Pop,R&B,Rap,Reggae,Rock,Techno," +
                "Industrial,Alternative,Ska,Death Metal,Pranks,Soundtrack,Euro-Techno,Ambient,Trip-Hop,Vocal,Jazz+Funk,Fusion,Trance,Classical," +
                "Instrumental,Acid,House,Game,Sound Clip,Gospel,Noise,AlternRock,Bass,Soul,Punk,Space,Meditative,Instrumental Pop," +
                "Instrumental Rock,Ethnic,Gothic,Darkwave,Techno-Industrial,Electronic,Pop-Folk,Eurodance,Dream,Southern Rock,Comedy,Cult," +
                "Gangsta,Top 40,Christian Rap,Pop/Funk,Jungle,Native American,Cabaret,New Wave,Psychadelic,Rave,Showtunes,Trailer,Lo-Fi,Tribal," +
                "Acid Punk,Acid Jazz,Polka,Retro,Musical,Rock & Roll,Hard Rock,Folk,Folk-Rock,National Folk,Swing,Fast Fusion,Bebob,Latin," +
                "Revival,Celtic,Bluegrass,Avantgarde,Gothic Rock,Progressive Rock,Psychedelic Rock,Symphonic Rock,Slow Rock,Big Band,Chorus," +
                "Easy Listening,Acoustic,Humour,Speech,Chanson,Opera,Chamber Music,Sonata,Symphony,Booty Bass,Primus,Porn Groove,Satire," +
                "Slow Jam,Club,Tango,Samba,Folklore,Ballad,Power Ballad,Rhythmic Soul,Freestyle,Duet,Punk Rock,Drum Solo,A Cappella,Euro-House," +
                "Dance Hall," +
                "Goa,Drum & Bass,Club-House,Hardcore Techno,Terror,Indie,BritPop,Punk,Polsk Punk,Beat,Christian Gangsta Rap,Heavy Metal,Black Metal," +
                "Crossover,Contemporary Christian,Christian Rock,Merengue,Salsa,Thrash Metal,Anime,JPop,Synthpop,Abstract,Art Rock,Baroque,Bhangra," +
                "Big Beat,Breakbeat,Chillout,Downtempo,Dub,EBM,Eclectic,Electro,Electroclash,Emo,Experimental,Garage,Global,IDM,Illbient,Industro-Goth," +
                "Jam Band,Krautrock,Leftfield,Lounge,Math Rock,New Romantic,Nu-Breakz,Post-Punk,Post-Rock,Psytrance,Shoegaze,Space Rock,Trop Rock," +
                "World Music,Neoclassical,Audiobook,Audio Theatre,Neue Deutsche Welle,Podcast,Indie Rock,G-Funk,Dubstep,Garage Rock,Psybient").split(
            ",").withIndex().associate { it.index to it.value }  // by the number that the old tags have
    val FRAMES = mapOf(
        "TIT2" to "title", "TT2" to "title",
        "TPE1" to "artist", "TP1" to "artist",
        "TALB" to "album", "TAL" to "album",
        "TPE2" to "album_artist", "TP2" to "album_artist",
        "TRCK" to "track", "TRK" to "track",
        "TPOS" to "disc", "TPA" to "disc",
        "TDRC" to "date",
        "TYER" to "year", "TYE" to "year", "TDRL" to "year",
        "TCON" to "genre", "TCO" to "genre",
    )
    val ATOMS = mapOf("\u00a9nam" to "title", "\u00a9ART" to "artist", "\u00a9alb" to "album", "aART" to "album_artist", "\u00a9day" to "date", "\u00a9gen" to "genre")  // bytes as latin-1
    val INFO = mapOf("INAM" to "title", "IART" to "artist", "IPRD" to "album", "ICRD" to "date", "IGNR" to "genre", "IPRT" to "track", "ITRK" to "track")

    val OWN = mapOf("replaygain_album_gain" to "replaygain_album_gain", "album artist" to "album_artist", "albumartist" to "album_artist")  // frames with a name of their own
    val LATIN = re.compile(b("""[A-Z0-9]{4}"""))

    /** This is no music file that can be read. */
    class No(words: String = "") : Exception(words)

    /** One that is read, with an end to everything. */
    class _File(f: File) {
        var f: File = f; var end: Long = f.seek(0, 2)
        var _read = 0; var _pieces = 0; var _until = time.monotonic() + SECONDS
        init {
            f.seek(0)
        }

        fun seek(pos: Long, whence: Int = 0): Long = f.seek(pos, whence)
        fun tell(): Long = f.tell()

        /** Before each step of a way that the file itself decides on. */
        fun piece() {
            _pieces += 1
            if (_pieces > PIECES || time.monotonic() > _until) {
                throw No("it does not end")
            }
        }

        /** At most `n` bytes: fewer at the end. */
        fun some(n: Int): ByteArray {
            piece()
            val b = f.read(maxOf(0, minOf(n, INDEX)))
            _read += len(b)
            if (_read > ALL) {
                throw No("too large")
            }
            return b
        }

        fun take(n: Long, most: Int = MOST): ByteArray {
            if (!(n >= 0 && n <= most) || n > end) {
                throw No("too large")
            }
            val b = some(n.toInt())
            if (len(b).toLong() != n) {
                throw No("it breaks off")
            }
            return b
        }
    }

    fun _words(kind: Int, b: ByteArray): List<String> {
        var b = b
        var how = mapOf(0 to "latin-1", 1 to "utf-16", 2 to "utf-16be", 3 to "utf-8").get(kind, "latin-1")
        if (kind in listOf(1, 2)) {
            b = b.cut(0, len(b).floorDiv(2) * 2)
        }
        if (how == "utf-16" && !(len(b) >= 2 && (b.at(0) == 0xFF && b.at(1) == 0xFE || b.at(0) == 0xFE && b.at(1) == 0xFF))) {
            how = "utf-16le"  // without a mark Python reads the small end first, Java the big one
        }
        return b.cut(0, TEXT).decode(how, "replace").split("\u0000").map { w -> w.strip("\ufeff \t\r\n") }
    }

    fun _text(kind: Int, b: ByteArray): String {
        return _words(kind, b)[0]  // the first of several
    }

    fun _sync(b: ByteArray): Int {
        return b.at(0) shl 21 or (b.at(1) shl 14) or (b.at(2) shl 7) or b.at(3)
    }

    /** Of a frame in an ID3v2.4 tag. Some programs wrote it as in 2.3: that one counts when only then another frame follows, or the end. */
    fun _size(b: ByteArray, at: Int): Long {
        val here = b.cut(at + 4, at + 8)
        val right = _sync(here).toLong(); val old = int.fromBytes(here)

        fun follows(size: Long): Boolean {
            val from_ = minOf(at + 10 + size, len(b).toLong()).toInt()
            val after = b.cut(from_, minOf(at + 14 + size, len(b).toLong()).toInt())
            return len(b).toLong() == at + 10 + size || after.cut(0, 1).contentEquals(b("\u0000")) || LATIN.fullmatch(after) != null
        }

        return if (here.indices.maxOf { here.at(it) } > 127 || right != old && !follows(right) && follows(old)) old else right
    }

    /** The frames of an ID3v2 tag: `b` begins with its ten bytes. */
    fun _id3(f: _File, b: ByteArray, tags: MutableMap<String, String>, found: MutableMap<String, Any>) {
        var b = b
        val (kind_, flags_, b_) = Triple(b.at(3), b.at(5), b.cut(10)); val kind = kind_; val flags = flags_; b = b_
        val apart = flags and 0x80  // each FF has a zero behind it
        if (apart != 0 && kind < 4) {
            b = b.decode("latin-1").replace("\u00ff\u0000", "\u00ff").encode("latin-1")
        }
        var at = 0
        if ((flags and 0x40) != 0 && kind > 2 && len(b) >= 4) {
            at = minOf(if (kind == 4) _sync(b).toLong() else 4 + int.fromBytes(b.cut(0, 4)), len(b).toLong()).toInt()  // beyond the end is the end
        }
        val head = if (kind == 2) 6 else 10
        while (at + head <= len(b) && b.at(at) != 0) {
            f.piece()
            val name = b.cut(at, at + head - (if (kind == 2) 3 else 6)).decode("latin-1")
            val size = if (kind == 2) int.fromBytes(b.cut(at + 3, at + 6)) else if (kind == 4) _size(b, at) else int.fromBytes(b.cut(at + 4, at + 8))
            val more = if (kind > 2) b.at(at + 9) else 0
            val next = minOf(at + head + size, len(b).toLong()).toInt()
            val (said_, at_) = Pair(b.cut(at + head, next), next); var said = said_; at = at_
            var locked: Int
            if (kind == 3) {
                said = if ((more and 0x20) != 0) said.cut(1) else said; locked = more and 0xC0
            } else {
                said = said.cut((more shr 6 and 1) + 4 * (more and 1)); locked = more and 0x0C  // a group's letter, the length once more
                if (kind == 4 && (apart != 0 || (more and 0x02) != 0)) {
                    said = said.decode("latin-1").replace("\u00ff\u0000", "\u00ff").encode("latin-1")
                }
            }
            if (said.isEmpty() || locked != 0) {  // or packed
                continue
            }
            if (name in FRAMES) {
                tags.getOrPut(FRAMES.getValue(name)) { _text(said.at(0), said.cut(1)) }
            } else if (name in listOf("APIC", "PIC") && "picture" !in found) {
                val wide = if (said.at(0) in listOf(1, 2)) 2 else 1
                val zero = (1 until len(said)).firstOrNull { said.at(it) == 0 }
                val from_ = if (name == "PIC") 4 else if (zero != null) zero + 1 else len(said)
                var end = from_ + 1  // behind it a few words, in one or two bytes a letter
                while (end < minOf(len(said), 2000) && !said.cut(end, end + wide).contentEquals(ByteArray(wide))) {
                    end += wide
                }
                found["picture"] = said.cut(end + wide)
            } else if (name in listOf("TXXX", "TXX")) {
                val words = _words(said.at(0), said.cut(1, 1000))
                if (len(words) > 1 && words[0].lower() in OWN) {
                    tags.getOrPut(OWN.getValue(words[0].lower())) { words[1] }
                }
            }
        }
        val m = re.match("""(?:\((\d{1,3})\)(.*)|(\d{1,3})$)""", tags.get("genre", ""))
        if (m != null) {
            tags["genre"] = m[2] or { GENRES.get(int(m[1] or { m[3] }), tags.getValue("genre")) }
        }
    }

    fun _flac(f: _File, tags: MutableMap<String, String>, found: MutableMap<String, Any>, picture: Boolean): Dict {
        var last = 0; var about = dictOf()
        while (last == 0) {
            val h = f.take(4)
            last = h.at(0) shr 7; val kind = h.at(0) and 127; val size = int.fromBytes(h.cut(1))
            if (kind == 6 && !picture) {
                found["picture"] = found["picture"] or { (size > 32) }  // its words alone are as long: there is something in it
                f.seek(size, 1)
                continue
            }
            var b: ByteArray
            if (kind in listOf(0, 4, 6)) {
                b = f.take(size)
            } else {
                f.seek(size, 1)
                continue
            }
            if (kind == 0 && size >= 18) {
                val v = int.fromBytes(b.cut(10, 18))
                val rate = v ushr 44; val samples = v and ((1L shl 36) - 1)
                about = dictOf(
                    "codec_name" to "flac",
                    "sample_rate" to rate.toInt(),
                    "channels" to ((v ushr 41) and 7).toInt() + 1,
                    "bits_per_raw_sample" to ((v ushr 36) and 31).toInt() + 1,
                    "duration" to (if (rate != 0L) truediv(samples, rate) else 0),
                )
            } else if (kind == 4) {
                var at = minOf(4 + int.fromBytes(b.cut(0, 4), "little"), len(b).toLong()).toInt()  // beyond the end is the end
                val (count_, at_) = Pair(int.fromBytes(b.cut(at, at + 4), "little"), at + 4); val count = count_; at = at_
                for (i in 0 until minOf(count, 10_000L).toInt()) {
                    val n = int.fromBytes(b.cut(at, at + 4), "little")
                    var (name, eq_, value) = b.cut(at + 4, at + 4 + minOf(n, TEXT.toLong()).toInt()).decode("utf-8", "replace").partition("=")
                    at = minOf(at + 4 + n, len(b).toLong()).toInt()
                    name = mapOf("tracknumber" to "track", "discnumber" to "disc", "albumartist" to "album_artist").get(name.lower(), name.lower())
                    var before = ""
                    if (eq_.isNotEmpty() && value.isNotEmpty() && len(tags.get(name, "").also { before = it }) < TEXT) {
                        tags[name] = if (before.isNotEmpty()) "${before};${value}" else value  // said twice: both, as ffprobe says it
                    }
                    if (at >= len(b)) {
                        break
                    }
                }
            } else if (kind == 6 && "picture" !in found) {
                var at = 4
                for (i in 0 until 2) {
                    at = minOf(at + 4 + int.fromBytes(b.cut(at, at + 4)), len(b).toLong()).toInt()
                }
                found["picture"] = b.cut(at + 20, minOf(at + 20 + int.fromBytes(b.cut(at + 16, at + 20)), len(b).toLong()).toInt())
            }
        }
        return about
    }

    val RATES = mapOf(3 to listOf(44100, 48000, 32000), 2 to listOf(22050, 24000, 16000), 0 to listOf(11025, 12000, 8000))
    val KBITS = mapOf(true to listOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320), false to listOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160))

    fun _mp3(f: _File, begin: Long, end: Long): Dict {
        var begin = begin
        f.seek(begin)
        var b = f.some(8_000)  // mostly it begins at once
        while (b.isNotEmpty() && b.indices.all { b.at(it) == 0 } && f.tell() - begin < MOST) {  // room that was left behind the tag
            begin += len(b)
            b = f.some(200_000)
        }
        try {
            return _first(b, begin, end)
        } catch (e: No) {
            return _first(b + f.some(192_000), begin, end)
        }
    }

    fun _first(b: ByteArray, begin: Long, end: Long): Dict {
        for (at in 0 until len(b) - 200) {
            if (b.at(at) != 0xFF || (b.at(at + 1) and 0xE6) != 0xE2) {  // layer III only
                continue
            }
            val kind = b.at(at + 1) shr 3 and 3; val k = b.at(at + 2) shr 4; val r = b.at(at + 2) shr 2 and 3
            if (kind == 1 || k in listOf(0, 15) || r == 3) {
                continue
            }
            val rate = RATES.getValue(kind)[r]; val kbits = KBITS.getValue(kind == 3)[k]; val mono = (b.at(at + 3) shr 6) == 3; val each = if (kind == 3) 1152 else 576
            val size = (each.floorDiv(8) * kbits * 1000).floorDiv(rate) + (b.at(at + 2) shr 1 and 1)
            val after = b.cut(at + size, at + size + 2)
            if (len(after) == 2 && (after.at(0) != 0xFF || (after.at(1) and 0xFE) != (b.at(at + 1) and 0xFE))) {
                continue
            }
            val x = at + 4 + (if (kind == 3) if (mono) 17 else 32 else if (mono) 9 else 17)
            var count = 0L; var cut = 0L
            if (b.cut(x, x + 4).decode("latin-1") in listOf("Xing", "Info") && (b.at(x + 7) and 1) != 0) {
                count = int.fromBytes(b.cut(x + 8, x + 12))
                val lame = x + 8 + 4 * (b.at(x + 7) and 3).countOneBits() + (if ((b.at(x + 7) and 4) != 0) 100 else 0) + (if ((b.at(x + 7) and 8) != 0) 4 else 0)
                if (b.cut(lame, lame + 4).decode("latin-1") in listOf("LAME", "Lavf", "Lavc")) {
                    val v = int.fromBytes(b.cut(lame + 21, lame + 24))
                    cut = (v shr 12) + (v and 4095)
                }
            } else if (b.cut(at + 36, at + 40).contentEquals(b("VBRI"))) {
                count = int.fromBytes(b.cut(at + 50, at + 54))
            }
            val long = if (count != 0L) truediv(count * each - cut, rate) else truediv((end - begin - at) * 8, kbits * 1000)
            return dictOf("codec_name" to "mp3", "sample_rate" to rate, "channels" to (if (mono) 1 else 2), "duration" to (if (long > 0) long else 0), "guessed" to (count == 0L))
        }
        throw No("no MP3")
    }

    fun _boxes(f: _File, b: ByteArray): Sequence<Pair<ByteArray, ByteArray>> = sequence {
        var at = 0L
        while (at + 8 <= len(b)) {
            f.piece()
            val size = int.fromBytes(b.cut(at.toInt(), at.toInt() + 4))
            if (size < 8) {
                return@sequence
            }
            yield(Pair(b.cut(at.toInt() + 4, at.toInt() + 8), b.cut(at.toInt() + 8, minOf(at + size, len(b).toLong()).toInt())))  // no copy: they lie one in the other (in Kotlin a copy: there is no memoryview)
            at += size
        }
    }

    fun _inside(f: _File, b: ByteArray, vararg names: ByteArray): ByteArray {
        var b = b
        for (name in names) {
            b = _boxes(f, b).filter { (n, x) -> n.contentEquals(name) }.map { (n, x) -> x }.firstOrNull() ?: b("")
        }
        return b
    }

    /** What an `mp4a` holds, by the number deep in its description: mostly AAC, seldom an MP3. */
    fun _mp4a(esds: ByteArray): String {
        var at = 4
        for ((tag, skip) in listOf(Pair(3, 3), Pair(4, 0))) {
            if (at >= len(esds) || esds.at(at) != tag) {
                return "aac"
            }
            at += 1
            while ((esds.at(at) and 0x80) != 0) {
                at += 1
            }
            at += 1 + skip
        }
        return mapOf(0x69 to "mp3 in mp4", 0x6B to "mp3 in mp4").get(esds.at(at), "aac")
    }

    fun _m4a(f: _File, end: Long, tags: MutableMap<String, String>, found: MutableMap<String, Any>): Dict {
        f.seek(0)
        var moov = b("")
        while (f.tell() + 8 <= end && moov.isEmpty()) {
            val h = f.take(8)
            val size = int.fromBytes(h.cut(0, 4))
            val rest = if (size == 1L) int.fromBytes(f.take(8)).let { if (it < 0) Long.MAX_VALUE else it } - 16 else size - 8  // 8 bytes without a sign
            if (h.cut(4).contentEquals(b("moov"))) {
                moov = f.take(rest, INDEX)
            } else if (size == 0L || rest < 0) {
                break
            } else {
                f.seek(rest, 1)
            }
        }
        var about: Dict? = null
        // for ... else: nothing found, `about` stays null
        for ((name, trak) in _boxes(f, moov)) {
            if (name.contentEquals(b("trak")) && _inside(f, trak, b("mdia"), b("hdlr")).cut(8, 12).contentEquals(b("soun"))) {
                val mdhd = _inside(f, trak, b("mdia"), b("mdhd")); val stsd = _inside(f, trak, b("mdia"), b("minf"), b("stbl"), b("stsd"))
                val (scale, long) = if (mdhd.at(0) != 0) struct.unpack(">IQ", mdhd.cut(20, 32)) else struct.unpack(">II", mdhd.cut(12, 20))
                val kind = stsd.cut(12, 16)
                val esds = _inside(f, stsd.cut(44), b("esds"))
                val made = dictOf(
                    "codec_name" to (if (kind.contentEquals(b("mp4a"))) _mp4a(esds) else kind.decode("latin-1").strip()),
                    "channels" to int.fromBytes(stsd.cut(32, 34)).toInt(),
                    "sample_rate" to (int.fromBytes(stsd.cut(40, 42)) or { scale }),
                    "duration" to truediv(long.toULong().toDouble(), scale),
                )
                var own = b("")
                if (kind.contentEquals(b("alac")) && _inside(f, stsd.cut(44), b("alac")).also { own = it }.isNotEmpty()) {
                    made.putAll(dictOf("bits_per_raw_sample" to own.at(9), "channels" to own.at(13), "sample_rate" to int.fromBytes(own.cut(24, 28))))
                }
                about = made
                break
            }
        }
        if (about == null) {
            throw No("no sound")
        }
        for ((name, b) in _boxes(f, _inside(f, moov, b("udta"), b("meta")).cut(4))) {
            for ((atom, x) in if (name.contentEquals(b("ilst"))) _boxes(f, b) else emptySequence()) {
                val data = _inside(f, x, b("data")).cut(8)
                val key = atom.decode("latin-1")
                if (key in ATOMS) {
                    tags.getOrPut(ATOMS.getValue(key)) { data.cut(0, TEXT).decode("utf-8", "replace") }
                } else if (key in listOf("trkn", "disk") && len(data) >= 4) {
                    tags[if (key == "trkn") "track" else "disc"] = str(int.fromBytes(data.cut(2, 4)))
                } else if (key == "gnre" && len(data) >= 2) {
                    tags.getOrPut("genre") { GENRES.get(int.fromBytes(data.cut(0, 2)).toInt() - 1, "") }
                } else if (key == "covr" && data.isNotEmpty()) {
                    found.getOrPut("picture") { data }
                }
            }
        }
        return about
    }

    // how the sound of an AIFF is written: the kind, and the bits when they are not what the file says
    val AIFC = mapOf(  // the bytes as latin-1
        "NONE" to "s{}be",
        "twos" to "s{}be",
        "sowt" to "s{}le",
        "fl32" to "f32be",
        "FL32" to "f32be",
        "fl64" to "f64be",
        "FL64" to "f64be",
        "in24" to "s24be",
        "in32" to "s32be",
    )

    /** WAV and AIFF: pieces with a name and a size. */
    fun _pieces(f: _File, begin: Long, end: Long, big: Boolean, tags: MutableMap<String, String>, found: MutableMap<String, Any>): Dict {
        val order = if (big) "big" else "little"; val about = dictOf(); var fAt = begin + 12; var long = 0L; val later = mutableMapOf<String, String>()
        while (fAt + 8 <= end) {
            f.seek(fAt)
            val head = f.take(8)
            val name = head.cut(0, 4).decode("latin-1"); var size = int.fromBytes(head.cut(4), order)
            fAt += 8 + size + (size and 1)
            if (name == "fmt " && size >= 16) {
                val (kind_, ch_, rate_, per_, _, bits_) = struct.unpack("<HHIIHH", f.take(16)); var kind = kind_; val ch = ch_; val rate = rate_; val per = per_; val bits = bits_
                if (kind == 0xFFFEL && size >= 26) {
                    kind = int.fromBytes(f.take(10).cut(8), "little")
                }
                if (kind !in listOf(1L, 3L)) {
                    throw No("packed in another way")
                }
                about.putAll(dictOf(
                    "codec_name" to "pcm_${if (kind == 3L) "f" else if (bits == 8L) "u" else "s"}${bits}le",
                    "channels" to ch,
                    "sample_rate" to rate,
                    "bits_per_sample" to bits,
                ))
                about["per"] = per
            } else if (name == "data" && truthy(about["per"])) {
                val here = end - f.tell()
                size = if (size == 0xFFFFFFFFL && long != 0L) long else size
                about["duration"] = truediv(minOf(size, here), about.long("per"))
                fAt = if (size <= here) maxOf(fAt, begin + 12) else end  // behind a sound of more than 4 GB nothing is looked for
            } else if (name == "ds64" && size >= 16) {
                long = int.fromBytes(f.take(16).cut(8), "little").let { if (it < 0) Long.MAX_VALUE else it }  // 8 bytes without a sign
            } else if (name == "COMM" && size >= 18) {
                val (ch_, n_, bits_, e_, m_) = struct.unpack(">hIhHQ", f.take(18)); val ch = ch_; val n = n_; val bits = bits_; val e = e_; val m = m_
                val rate = if (16383 <= e && e < 16383 + 32) kotlin.math.round(m.toULong().toDouble() * pow(2.0, e - 16383 - 63)).toLong() else 0L
                val how = if (size >= 22) AIFC[f.take(4).decode("latin-1")] else "s{}be"
                if (how.isNullOrEmpty()) {
                    throw No("packed in another way")
                }
                about.putAll(dictOf(
                    "codec_name" to "pcm_${how.replace("{}", bits.toString())}",
                    "channels" to ch,
                    "sample_rate" to rate,
                    "bits_per_sample" to bits,
                    "duration" to (if (rate != 0L) truediv(n, rate) else 0),
                ))
            } else if (big && name in listOf("NAME", "AUTH")) {
                val x = f.take(minOf(size, TEXT.toLong()))
                val z = x.indexOf(0.toByte())
                later[if (name == "NAME") "title" else "artist"] = x.cut(0, if (z < 0) null else z).decode("utf-8", "replace").strip()
            } else if (name in listOf("ID3 ", "id3 ") && 10 < size && size <= MOST) {
                _id3(f, f.take(size), tags, found)
            } else if (name == "LIST" && 4 < size && size <= MOST && f.take(4).contentEquals(b("INFO"))) {
                val b = f.take(size - 4); var at = 0
                while (at + 8 <= len(b)) {
                    f.piece()
                    val n = int.fromBytes(b.cut(at + 4, at + 8), "little")
                    val key = b.cut(at, at + 4).decode("latin-1")
                    if (key in INFO) {
                        val x = b.cut(at + 8, at + 8 + minOf(n, TEXT.toLong()).toInt())
                        val z = x.indexOf(0.toByte())
                        val said = x.cut(0, if (z < 0) null else z)
                        try {
                            val words = said.decode()
                            tags.getOrPut(INFO.getValue(key)) { words }
                        } catch (e: UnicodeError) {
                            tags.getOrPut(INFO.getValue(key)) { said.decode("latin-1") }
                        }
                    }
                    at = minOf(at + 8 + n + (n and 1), len(b).toLong()).toInt()
                }
            }
        }
        about.remove("per")
        for ((name, said) in later) {
            tags.getOrPut(name) { said }
        }
        return about
    }

    /** (what ffprobe would say, the picture inside or b""). `picture`: False when only the words are wanted: a FLAC's is jumped over then. */
    fun read(path: Path, picture: Boolean = true): Pair<Dict, ByteArray> {
        val tags: MutableMap<String, String> = mutableMapOf()
        val found: MutableMap<String, Any> = mutableMapOf()
        var about = dictOf()
        try {
            with_(open(path, "rb")) { opened ->
                val f = _File(opened)
                val end = f.end
                var h = f.take(12)
                var begin = 0L
                for (i in 0 until 5) {  // some files have two
                    if (!h.cut(0, 3).contentEquals(b("ID3"))) {
                        break
                    }
                    val size = 10 + _sync(h.cut(6, 10))
                    f.seek(begin)
                    _id3(f, f.take(minOf(size.toLong(), end - begin, MOST.toLong())), tags, found)  // of a larger one its beginning
                    begin += size
                    f.seek(begin)
                    h = f.some(12)
                }
                val first = h.cut(0, 4).decode("latin-1"); val then = h.cut(8).decode("latin-1")
                if (first == "fLaC") {
                    f.seek(begin + 4)
                    about = _flac(f, tags, found, picture)
                } else if (first in listOf("RIFF", "RF64") && then == "WAVE") {
                    about = _pieces(f, begin, end, false, tags, found)
                } else if (first == "FORM" && then in listOf("AIFF", "AIFC")) {
                    about = _pieces(f, begin, end, true, tags, found)
                } else if (h.cut(4, 8).contentEquals(b("ftyp"))) {
                    about = _m4a(f, end, tags, found)
                } else {
                    about = _mp3(f, begin, end)
                    f.seek(maxOf(0L, end - 128))
                    val t = f.some(128)
                    if (t.cut(0, 3).contentEquals(b("TAG")) && tags.isEmpty()) {  // the old kind counts only alone, as with ffprobe
                        for ((name, a, b) in listOf(Triple("title", 3, 33), Triple("artist", 33, 63), Triple("album", 63, 93), Triple("date", 93, 97))) {
                            val x = t.cut(a, b)
                            val z = x.indexOf(0.toByte())
                            val said = x.cut(0, if (z < 0) null else z).decode("latin-1").strip()
                            if (said.isNotEmpty()) {
                                tags.getOrPut(name) { said }
                            }
                        }
                        if (t.at(125) == 0 && t.at(126) != 0) {
                            tags.getOrPut("track") { str(t.at(126)) }
                        }
                        if (t.at(127) in GENRES) {
                            tags.getOrPut("genre") { GENRES.getValue(t.at(127)) }
                        }
                    }
                }
            }
        } catch (e: No) {
            throw e
        } catch (e: Throwable) { if (e is BaseException) throw e
            throw No(traceback.typeName(e))
        }
        if (!truthy(about["sample_rate"]) || !truthy(about["channels"])) {
            throw No("no sound")
        }
        var guessed = truthy(about.pop("guessed", false))  // the length, from the first piece's bit rate, or not said at all: the decoder knows better
        val streams = mutableListOf(dictOf("codec_type" to "audio", *about.pairs))
        if (truthy(found["picture"])) {
            streams.add(dictOf("codec_type" to "video", "disposition" to dictOf("attached_pic" to 1)))
        }
        var seconds: Number = about.get("duration", 0) as Number
        if (!(seconds.toDouble() >= 0 && seconds.toDouble() <= LONGEST)) {
            seconds = 0  // as it stands there it is nonsense
        }
        guessed = guessed || seconds.toDouble() == 0.0
        val said = dictOf("format" to dictOf("duration" to seconds, "tags" to LinkedHashMap<String, Any?>(tags.filter { (k, v) -> v.isNotEmpty() }), "guessed" to guessed), "streams" to streams)
        return Pair(said, if (picture) found["picture"] as ByteArray? ?: b("") else b(""))
    }
}
