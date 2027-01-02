/** What Python's `bytes` can do. Where a text has the same function, it goes by the same name. */
package base

private fun ByteArray.has(part: ByteArray, at: Int): Boolean = at >= 0 && at + part.size <= size && part.indices.all { this[at + it] == part[it] }

/** With several: any of them, as Python's tuple. */
fun ByteArray.startsWith(vararg prefixes: ByteArray): Boolean = prefixes.any { has(it, 0) }

fun ByteArray.endsWith(vararg suffixes: ByteArray): Boolean = suffixes.any { has(it, size - it.size) }

fun ByteArray.removeprefix(prefix: ByteArray): ByteArray = if (startsWith(prefix)) cut(prefix.size) else this

fun ByteArray.removesuffix(suffix: ByteArray): ByteArray = if (suffix.isNotEmpty() && endsWith(suffix)) cut(0, size - suffix.size) else this

/** `x.find(part, from, to)`: -1 when it is not there. Below 0 both count from the end. */
fun ByteArray.find(part: ByteArray, from: Int = 0, to: Int? = null): Int {
    val begin = if (from < 0) maxOf(0, size + from) else from
    val end = (if (to == null) size else if (to < 0) maxOf(0, size + to) else minOf(to, size)) - part.size
    for (at in begin..end) if ((part.isEmpty() || this[at] == part[0]) && has(part, at)) return at
    return -1
}

fun ByteArray.rfind(part: ByteArray): Int = (size - part.size downTo 0).firstOrNull { has(part, it) } ?: -1

fun ByteArray.index(part: ByteArray, from: Int = 0, to: Int? = null): Int = find(part, from, to).also { if (it < 0) throw ValueError("subsection not found") }

operator fun ByteArray.contains(part: ByteArray): Boolean = find(part) >= 0

/** Where `part` is, each behind the one before, `most` at most. */
private fun ByteArray.places(part: ByteArray, most: Int = -1): List<Int> {
    val out = mutableListOf<Int>()
    var at = if (most == 0) -1 else find(part)
    while (at >= 0) {
        out.add(at)
        at = if (out.size == most) -1 else find(part, at + part.size)
    }
    return out
}

fun ByteArray.count(part: ByteArray): Int = if (part.isEmpty()) size + 1 else places(part).size

fun ByteArray.replace(old: ByteArray, new: ByteArray, count: Int = -1): ByteArray {
    if (old.isEmpty()) { // before each byte, and at the end
        val n = if (count < 0) size + 1 else minOf(count, size + 1)
        return ByteSink(size + n * new.size).also { out -> for (i in 0..size) { if (i < n) out.write(new); if (i < size) out.write(this[i].toInt()) } }.bytes()
    }
    val all = places(old, count)
    if (all.isEmpty()) return this
    val out = ByteSink(size + all.size * (new.size - old.size))
    var from = 0
    for (at in all) {
        out.write(this, from, at - from)
        out.write(new)
        from = at + old.size
    }
    out.write(this, from)
    return out.bytes()
}

private val SPACE = byteArrayOf(32, 9, 10, 13, 11, 12)

/** Without those of `chars` at both ends; without `chars`, without spaces and ends of lines. */
fun ByteArray.strip(chars: ByteArray? = null): ByteArray = lstrip(chars).rstrip(chars)

fun ByteArray.lstrip(chars: ByteArray? = null): ByteArray = cut(indexOfFirst { it !in (chars ?: SPACE) }.let { if (it < 0) size else it })

fun ByteArray.rstrip(chars: ByteArray? = null): ByteArray = cut(0, indexOfLast { it !in (chars ?: SPACE) } + 1)

/** `x.split()`: the words, whatever space is between them. */
fun ByteArray.split(): MutableList<ByteArray> = split(null)

fun ByteArray.split(sep: ByteArray?, most: Int = -1): MutableList<ByteArray> {
    val out = mutableListOf<ByteArray>()
    if (sep != null) {
        if (sep.isEmpty()) throw ValueError("empty separator")
        var from = 0
        for (at in places(sep, most)) {
            out.add(cut(from, at))
            from = at + sep.size
        }
        out.add(cut(from))
        return out
    }
    var at = 0
    while (true) {
        while (at < size && this[at] in SPACE) at++
        if (at == size) return out
        if (out.size == most) return out.also { it.add(cut(at)) }
        val from = at
        while (at < size && this[at] !in SPACE) at++
        out.add(cut(from, at))
    }
}

/** A line ends at \n, \r\n or \r, and nowhere else. */
fun ByteArray.splitlines(keepends: Boolean = false): MutableList<ByteArray> {
    val out = mutableListOf<ByteArray>()
    var from = 0
    while (from < size) {
        var end = from
        while (end < size && this[end] != 10.toByte() && this[end] != 13.toByte()) end++
        val next = if (end == size) end else if (this[end] == 13.toByte() && end + 1 < size && this[end + 1] == 10.toByte()) end + 2 else end + 1
        out.add(cut(from, if (keepends) next else end))
        from = next
    }
    return out
}

fun ByteArray.partition(sep: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
    if (sep.isEmpty()) throw ValueError("empty separator")
    return find(sep).let { if (it < 0) Triple(this, ByteArray(0), ByteArray(0)) else Triple(cut(0, it), sep, cut(it + sep.size)) }
}

fun ByteArray.rpartition(sep: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
    if (sep.isEmpty()) throw ValueError("empty separator")
    return rfind(sep).let { if (it < 0) Triple(ByteArray(0), ByteArray(0), this) else Triple(cut(0, it), sep, cut(it + sep.size)) }
}

/** In small letters, those of ASCII only. */
fun ByteArray.lower(): ByteArray = ByteArray(size) { if (this[it] in 65..90) (this[it] + 32).toByte() else this[it] }

fun ByteArray.upper(): ByteArray = ByteArray(size) { if (this[it] in 97..122) (this[it] - 32).toByte() else this[it] }
