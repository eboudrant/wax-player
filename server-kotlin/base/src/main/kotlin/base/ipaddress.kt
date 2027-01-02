package base

/**
 * Python's `ipaddress`, with the tables of Python 3.14: which addresses are somebody's own, and which the whole world can reach. An address is kept as its
 * bytes, 4 or 16 of them. For `int(a) >> 64`, which Python's numbers allow, there is [Address.high].
 */
object ipaddress {
    class AddressValueError(words: String) : ValueError(words)

    class NetmaskValueError(words: String) : ValueError(words)

    sealed class Address(val packed: ByteArray) : Comparable<Address> {
        abstract val version: Int
        abstract val isPrivate: Boolean
        abstract val isGlobal: Boolean
        abstract val isLoopback: Boolean
        abstract val isLinkLocal: Boolean
        abstract val isMulticast: Boolean
        abstract val isReserved: Boolean
        abstract val isUnspecified: Boolean

        /** "::ffff:192.168.1.5" is this one of IPv4. Null for all others. */
        open val ipv4Mapped: IPv4Address? get() = null

        /** What stands before the last 64 bits; 0 for IPv4. */
        val high: Long get() = if (packed.size == 4) 0 else packed.take(8).fold(0L) { n, b -> n shl 8 or (b.toLong() and 255) }

        override fun equals(other: Any?) = other is Address && packed.contentEquals(other.packed)

        override fun hashCode() = packed.contentHashCode()

        override fun compareTo(other: Address): Int {
            if (version != other.version) throw TypeError("$this and $other are not of the same version")
            for (i in packed.indices) if (packed[i] != other.packed[i]) return (packed[i].toInt() and 255) - (other.packed[i].toInt() and 255)
            return 0
        }
    }

    class IPv4Address(packed: ByteArray) : Address(packed) {
        constructor(address: String) : this(bytesOf4(address))

        init {
            if (packed.size != 4) throw AddressValueError("${repr(packed)} (len ${packed.size} != 4) is not permitted as an IPv4 address")
        }

        override val version get() = 4
        override val isPrivate get() = PRIVATE_4.any { this in it } && PRIVATE_4_BUT.none { this in it }
        override val isGlobal get() = this !in SHARED_4 && !isPrivate
        override val isLoopback get() = this in LOOPBACK_4
        override val isLinkLocal get() = this in LINK_LOCAL_4
        override val isMulticast get() = this in MULTICAST_4
        override val isReserved get() = this in RESERVED_4
        override val isUnspecified get() = packed.all { it == 0.toByte() }

        override fun toString() = packed.joinToString(".") { (it.toInt() and 255).toString() }
    }

    class IPv6Address private constructor(packed: ByteArray, val scopeId: String?) : Address(packed) {
        constructor(packed: ByteArray) : this(packed, null)

        private constructor(parts: Pair<String, String?>) : this(bytesOf6(parts.first), parts.second)

        constructor(address: String) : this(scoped(address))

        init {
            if (packed.size != 16) throw AddressValueError("${repr(packed)} (len ${packed.size} != 16) is not permitted as an IPv6 address")
        }

        override val version get() = 6
        override val ipv4Mapped: IPv4Address? =
            if ((0..11).all { packed[it].toInt() == if (it < 10) 0 else -1 }) IPv4Address(packed.copyOfRange(12, 16)) else null
        override val isPrivate get() = ipv4Mapped?.isPrivate ?: (PRIVATE_6.any { this in it } && PRIVATE_6_BUT.none { this in it })
        override val isGlobal get() = ipv4Mapped?.isGlobal ?: !isPrivate
        override val isLoopback get() = ipv4Mapped?.isLoopback ?: (packed[15] == 1.toByte() && (0..14).all { packed[it] == 0.toByte() })
        override val isLinkLocal get() = ipv4Mapped?.isLinkLocal ?: (this in LINK_LOCAL_6)
        override val isMulticast get() = ipv4Mapped?.isMulticast ?: (this in MULTICAST_6)
        override val isReserved get() = ipv4Mapped?.isReserved ?: RESERVED_6.any { this in it }
        override val isUnspecified get() = ipv4Mapped?.isUnspecified ?: packed.all { it == 0.toByte() }

        override fun equals(other: Any?) = super.equals(other) && scopeId == (other as? IPv6Address)?.scopeId

        override fun hashCode() = super.hashCode() * 31 + (scopeId?.hashCode() ?: 0)

        override fun toString() = (ipv4Mapped?.let { "::ffff:$it" } ?: short(packed)) + (scopeId?.let { "%$it" } ?: "")
    }

    class Network internal constructor(address: Address, val prefixlen: Int, strict: Boolean) {
        val networkAddress: Address
        val version get() = networkAddress.version
        private val bits = address.packed.size * 8

        init {
            val first = ByteArray(address.packed.size) { (address.packed[it].toInt() and mask(it)).toByte() }
            if (strict && !first.contentEquals(address.packed)) throw ValueError("$address/$prefixlen has host bits set")
            networkAddress = if (first.contentEquals(address.packed)) address else made(first)
        }

        private fun mask(byte: Int): Int = (prefixlen - 8 * byte).coerceIn(0, 8).let { 255 shl (8 - it) and 255 }

        private fun made(b: ByteArray): Address = if (b.size == 4) IPv4Address(b) else IPv6Address(b)

        val netmask: Address get() = made(ByteArray(bits / 8) { mask(it).toByte() })
        val broadcastAddress: Address get() = made(ByteArray(bits / 8) { (networkAddress.packed[it].toInt() or mask(it).inv()).toByte() })

        operator fun contains(other: Address): Boolean =
            other.version == version && other.packed.indices.all { (other.packed[it].toInt() xor networkAddress.packed[it].toInt()) and mask(it) == 0 }

        /** The addresses for devices: without the network's own, and for IPv4 without the last one, which is everybody's. */
        fun hosts(): Sequence<Address> =
            sequence {
                val last = broadcastAddress
                var now = networkAddress
                if (bits - prefixlen < 2) yield(if (bits == prefixlen) made(now.packed) else now)
                while (now.packed.contentEquals(last.packed).not()) {
                    val b = now.packed.copyOf()
                    var i = b.size - 1
                    while (++b[i] == 0.toByte()) i--
                    now = made(b)
                    if (version == 6 || bits - prefixlen < 2 || now != last) yield(now)
                }
            }

        private fun both(ask: (Address) -> Boolean) = ask(networkAddress) && ask(broadcastAddress)

        val isPrivate: Boolean
            get() {
                val (all, but) = if (version == 4) PRIVATE_4 to PRIVATE_4_BUT else PRIVATE_6 to PRIVATE_6_BUT
                return all.any { net -> both { it in net } } && but.all { net -> both { it !in net } }
            }
        val isGlobal: Boolean get() = !(version == 4 && both { it in SHARED_4 }) && !isPrivate
        val isLoopback get() = both { it.isLoopback }
        val isLinkLocal get() = both { it.isLinkLocal }
        val isMulticast get() = both { it.isMulticast }
        val isReserved get() = both { it.isReserved }
        val isUnspecified get() = both { it.isUnspecified }

        override fun equals(other: Any?) = other is Network && networkAddress == other.networkAddress && prefixlen == other.prefixlen

        override fun hashCode() = networkAddress.hashCode() * 31 + prefixlen

        override fun toString() = "$networkAddress/$prefixlen"
    }

    fun ipAddress(address: String): Address {
        try {
            return IPv4Address(address)
        } catch (e: AddressValueError) {
            // the other kind, then
        }
        try {
            return IPv6Address(address)
        } catch (e: AddressValueError) {
            throw ValueError("${repr(address)} does not appear to be an IPv4 or IPv6 address")
        }
    }

    fun ipNetwork(address: String, strict: Boolean = true): Network {
        val none = ValueError("${repr(address)} does not appear to be an IPv4 or IPv6 network")
        val (ip, mask) = address.split("/").let { if (it.size > 2) throw none else it[0] to it.getOrNull(1) }
        try {
            return IPv4Address(ip).let { Network(it, prefix4(mask), strict) }
        } catch (e: ValueError) {
            if (e !is AddressValueError && e !is NetmaskValueError) throw e
        }
        try {
            return IPv6Address(ip).let { Network(it, prefix(mask ?: "128", 128), strict) }
        } catch (e: ValueError) {
            throw if (e is AddressValueError || e is NetmaskValueError) none else e
        }
    }

    // ── reading them ──

    private fun digits(x: String) = x.isNotEmpty() && x.all { it in '0'..'9' }

    private fun prefix(x: String, most: Int): Int =
        (if (digits(x)) x.toIntOrNull() else null)?.takeIf { it <= most } ?: throw NetmaskValueError("${repr(x)} is not a valid netmask")

    /** "24", "255.255.255.0", or "0.0.0.255", which says the same the other way round. */
    private fun prefix4(x: String?): Int {
        if (x == null) return 32
        try {
            return prefix(x, 32)
        } catch (e: NetmaskValueError) {
            val n = try {
                bytesOf4(x).fold(0L) { n, b -> n shl 8 or (b.toLong() and 255) }
            } catch (_: AddressValueError) {
                throw e
            }
            for (ones in listOf(n, n xor 0xFFFFFFFFL)) {
                val zeros = if (ones == 0L) 32 else ones.countTrailingZeroBits()
                if (ones shr zeros == (1L shl (32 - zeros)) - 1) return 32 - zeros
            }
            throw e
        }
    }

    private fun bytesOf4(x: String): ByteArray {
        if ('/' in x) throw AddressValueError("Unexpected '/' in ${repr(x)}")
        if (x.isEmpty()) throw AddressValueError("Address cannot be empty")
        val parts = x.split(".")
        if (parts.size != 4) throw AddressValueError("Expected 4 octets in ${repr(x)}")
        return ByteArray(4) {
            val p = parts[it]
            val wrong = when {
                p.isEmpty() -> "Empty octet not permitted"
                !digits(p) -> "Only decimal digits permitted in ${repr(p)}"
                p.length > 3 -> "At most 3 characters permitted in ${repr(p)}"
                p != "0" && p[0] == '0' -> "Leading zeros are not permitted in ${repr(p)}"
                p.toInt() > 255 -> "Octet $p (> 255) not permitted"
                else -> ""
            }
            if (wrong.isNotEmpty()) throw AddressValueError("$wrong in ${repr(x)}")
            p.toInt().toByte()
        }
    }

    private fun scoped(x: String): Pair<String, String?> {
        if ('/' in x) throw AddressValueError("Unexpected '/' in ${repr(x)}")
        val at = x.indexOf('%')
        if (at < 0) return x to null
        val scope = x.substring(at + 1)
        if (scope.isEmpty() || '%' in scope) throw AddressValueError("Invalid IPv6 address: \"${repr(x)}\"")
        return x.substring(0, at) to scope
    }

    private fun bytesOf6(x: String): ByteArray {
        fun no(words: String): Nothing = throw AddressValueError("$words in ${repr(x)}")
        if (x.isEmpty()) throw AddressValueError("Address cannot be empty")
        if (len(x) > 100) throw AddressValueError("At most 45 characters expected in ${repr("${x.cut(0, 45)}(${len(x) - 90} chars elided)${x.cut(-45)}")}")
        if (len(x) > 45) throw AddressValueError("At most 45 characters expected in ${repr(x)}")
        val parts = x.split(":", limit = 10).toMutableList()
        if (parts.size < 3) no("At least 3 parts expected")
        if ('.' in parts.last()) {
            val four = try {
                bytesOf4(parts.removeAt(parts.size - 1))
            } catch (e: AddressValueError) {
                no(e.message!!)
            }
            for (i in listOf(0, 2)) parts.add(((four[i].toInt() and 255 shl 8) or (four[i + 1].toInt() and 255)).toString(16))
        }
        if (parts.size > 9) no("At most 8 colons permitted")
        val gaps = (1 until parts.size - 1).filter { parts[it].isEmpty() }
        if (gaps.size > 1) no("At most one '::' permitted")
        var before = parts.size
        var after = 0
        if (gaps.isNotEmpty()) {
            before = gaps[0]
            after = parts.size - gaps[0] - 1
            if (parts[0].isEmpty() && --before > 0) no("Leading ':' only permitted as part of '::'")
            if (parts.last().isEmpty() && --after > 0) no("Trailing ':' only permitted as part of '::'")
            if (8 - before - after < 1) no("Expected at most 7 other parts with '::'")
        } else {
            if (parts.size != 8) no("Exactly 8 parts expected without '::'")
            if (parts[0].isEmpty()) no("Leading ':' only permitted as part of '::'")
            if (parts.last().isEmpty()) no("Trailing ':' only permitted as part of '::'")
        }
        val out = ByteArray(16)
        for (i in 0 until before + after) {
            val (from, to) = if (i < before) i to i else parts.size - after + i - before to 8 - after + i - before
            val p = parts[from]
            if (p.any { it !in "0123456789abcdefABCDEF" }) no("Only hex digits permitted in ${repr(p)}")
            if (p.length > 4) no("At most 4 characters permitted in ${repr(p)}")
            val n = p.toIntOrNull(16) ?: no("invalid literal for int() with base 16: ''")
            out[2 * to] = (n shr 8).toByte()
            out[2 * to + 1] = n.toByte()
        }
        return out
    }

    /** With the longest row of zeros left out. */
    private fun short(b: ByteArray): String {
        val parts = List(8) { ((b[2 * it].toInt() and 255 shl 8) or (b[2 * it + 1].toInt() and 255)).toString(16) }
        var (best, most) = 0 to 1
        for (i in 0..7) {
            val n = parts.drop(i).takeWhile { it == "0" }.size
            if (n > most) {
                best = i
                most = n
            }
        }
        return if (most < 2) parts.joinToString(":") else parts.take(best).joinToString(":") + "::" + parts.drop(best + most).joinToString(":")
    }

    // ── Python's tables ──

    private fun nets(x: String) = x.split(" ").map { ipNetwork(it) }

    private val LINK_LOCAL_4 = ipNetwork("169.254.0.0/16")
    private val LOOPBACK_4 = ipNetwork("127.0.0.0/8")
    private val MULTICAST_4 = ipNetwork("224.0.0.0/4")
    private val SHARED_4 = ipNetwork("100.64.0.0/10")
    private val PRIVATE_4 =
        nets(
            "0.0.0.0/8 10.0.0.0/8 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.0.0.0/24 192.0.0.170/31 192.0.2.0/24 192.168.0.0/16 198.18.0.0/15 " +
                "198.51.100.0/24 203.0.113.0/24 240.0.0.0/4 255.255.255.255/32"
        )
    private val PRIVATE_4_BUT = nets("192.0.0.9/32 192.0.0.10/32")
    private val RESERVED_4 = ipNetwork("240.0.0.0/4")

    private val LINK_LOCAL_6 = ipNetwork("fe80::/10")
    private val MULTICAST_6 = ipNetwork("ff00::/8")
    private val PRIVATE_6 =
        nets("::1/128 ::/128 ::ffff:0:0/96 64:ff9b:1::/48 100::/64 2001::/23 2001:db8::/32 2002::/16 3fff::/20 fc00::/7 fe80::/10")
    private val PRIVATE_6_BUT = nets("2001:1::1/128 2001:1::2/128 2001:3::/32 2001:4:112::/48 2001:20::/28 2001:30::/28")
    private val RESERVED_6 =
        nets("::/8 100::/8 200::/7 400::/6 800::/5 1000::/4 4000::/3 6000::/3 8000::/3 A000::/3 C000::/3 E000::/4 F000::/5 F800::/6 FE00::/9")
}
