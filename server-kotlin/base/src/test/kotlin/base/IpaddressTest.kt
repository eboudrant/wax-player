package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3. These guard the server against being sent to inner addresses. */
class IpaddressTest {
    private fun says(x: Boolean, word: String) = if (x) listOf(word) else emptyList()

    private fun all(p: Boolean, g: Boolean, lo: Boolean, ll: Boolean, m: Boolean, r: Boolean, u: Boolean) =
        (says(p, "private") + says(g, "global") + says(lo, "loopback") + says(ll, "link_local") + says(m, "multicast") + says(r, "reserved") + says(u, "unspecified")).joinToString(" ")

    @Test
    fun what_each_address_is() {
        for ((x, expected) in ADDRESSES) {
            val i = ipaddress.ipAddress(x)
            val words = all(i.isPrivate, i.isGlobal, i.isLoopback, i.isLinkLocal, i.isMulticast, i.isReserved, i.isUnspecified)
            assertEquals(x, expected, "$i: $words" + (i.ipv4Mapped?.let { " = $it" } ?: ""))
            assertEquals(x, if (':' in x) 6 else 4, i.version)
        }
    }

    @Test
    fun what_is_no_address() {
        for (x in NONE) assertEquals("${repr(x)} does not appear to be an IPv4 or IPv6 address", assertThrows(x, ValueError::class.java) { ipaddress.ipAddress(x) }.message)
    }

    @Test
    fun why_it_is_none() {
        for ((x, expected) in WHY)
            assertEquals(expected, assertThrows(x, ipaddress.AddressValueError::class.java) { x.drop(5).let { if (x[3] == '4') ipaddress.IPv4Address(it) else ipaddress.IPv6Address(it) } }.message)
    }

    @Test
    fun networks() {
        for ((x, strict, expected) in NETWORKS) {
            val got = try {
                val i = ipaddress.ipNetwork(x, strict)
                val hosts = if ((if (i.version == 4) 32 else 128) - i.prefixlen <= 8) i.hosts().toList() else emptyList()
                "$i ${i.netmask} ${i.broadcastAddress} " + all(i.isPrivate, i.isGlobal, i.isLoopback, i.isLinkLocal, i.isMulticast, i.isReserved, i.isUnspecified) +
                    (if (hosts.isEmpty()) "" else " ${hosts.size} ${hosts.first()} ${hosts.last()}")
            } catch (e: ValueError) {
                "! ${e.message}"
            }
            assertEquals(x, expected, got)
        }
    }

    @Test
    fun what_is_in_a_network() {
        val home = ipaddress.ipNetwork("192.168.0.0/16")
        assertTrue(ipaddress.ipAddress("192.168.255.255") in home)
        assertFalse(ipaddress.ipAddress("192.169.0.0") in home)
        assertFalse("as IPv6 it is another", ipaddress.ipAddress("::ffff:192.168.1.5") in home)
        assertTrue(ipaddress.ipAddress("fdff::1") in ipaddress.ipNetwork("fc00::/7"))
    }

    @Test
    fun which_are_the_same() {
        assertEquals(ipaddress.ipAddress("::1"), ipaddress.ipAddress("0:0:0:0:0:0:0:1"))
        assertFalse(ipaddress.ipAddress("fe80::1%en0") == ipaddress.ipAddress("fe80::1"))
        assertNull(ipaddress.ipAddress("10.0.0.1").ipv4Mapped)
        assertEquals(ipaddress.ipAddress("2001:db8:1:2::1").high, ipaddress.ipAddress("2001:db8:1:2:ffff::").high)
        assertEquals(0L, ipaddress.ipAddress("1.2.3.4").high)
        assertTrue(ipaddress.ipAddress("9.0.0.0") < ipaddress.ipAddress("10.0.0.0"))
    }

    private companion object {
        val ADDRESSES =
            mapOf(
                "0.0.0.0" to "0.0.0.0: private unspecified",
                "0.1.2.3" to "0.1.2.3: private",
                "1.1.1.1" to "1.1.1.1: global",
                "8.8.8.8" to "8.8.8.8: global",
                "9.255.255.255" to "9.255.255.255: global",
                "10.0.0.0" to "10.0.0.0: private",
                "10.0.0.1" to "10.0.0.1: private",
                "10.255.255.255" to "10.255.255.255: private",
                "11.0.0.0" to "11.0.0.0: global",
                "93.184.216.34" to "93.184.216.34: global",
                "100.63.255.255" to "100.63.255.255: global",
                "100.64.0.1" to "100.64.0.1: ",
                "100.127.255.255" to "100.127.255.255: ",
                "100.128.0.0" to "100.128.0.0: global",
                "126.255.255.255" to "126.255.255.255: global",
                "127.0.0.1" to "127.0.0.1: private loopback",
                "127.255.255.255" to "127.255.255.255: private loopback",
                "128.0.0.0" to "128.0.0.0: global",
                "169.253.255.255" to "169.253.255.255: global",
                "169.254.169.254" to "169.254.169.254: private link_local",
                "169.255.0.0" to "169.255.0.0: global",
                "172.15.255.255" to "172.15.255.255: global",
                "172.16.0.1" to "172.16.0.1: private",
                "172.31.255.255" to "172.31.255.255: private",
                "172.32.0.0" to "172.32.0.0: global",
                "192.0.0.1" to "192.0.0.1: private",
                "192.0.0.8" to "192.0.0.8: private",
                "192.0.0.9" to "192.0.0.9: global",
                "192.0.0.10" to "192.0.0.10: global",
                "192.0.0.11" to "192.0.0.11: private",
                "192.0.0.170" to "192.0.0.170: private",
                "192.0.0.171" to "192.0.0.171: private",
                "192.0.1.0" to "192.0.1.0: global",
                "192.0.2.5" to "192.0.2.5: private",
                "192.88.99.1" to "192.88.99.1: global",
                "192.167.255.255" to "192.167.255.255: global",
                "192.168.1.5" to "192.168.1.5: private",
                "192.169.0.0" to "192.169.0.0: global",
                "198.17.255.255" to "198.17.255.255: global",
                "198.18.0.1" to "198.18.0.1: private",
                "198.19.255.255" to "198.19.255.255: private",
                "198.20.0.0" to "198.20.0.0: global",
                "198.51.100.7" to "198.51.100.7: private",
                "203.0.113.9" to "203.0.113.9: private",
                "203.0.114.0" to "203.0.114.0: global",
                "223.255.255.255" to "223.255.255.255: global",
                "224.0.0.1" to "224.0.0.1: global multicast",
                "224.0.0.251" to "224.0.0.251: global multicast",
                "239.255.255.250" to "239.255.255.250: global multicast",
                "240.0.0.1" to "240.0.0.1: private reserved",
                "255.255.255.254" to "255.255.255.254: private reserved",
                "255.255.255.255" to "255.255.255.255: private reserved",
                "::" to "::: private reserved unspecified",
                "::1" to "::1: private loopback reserved",
                "::2" to "::2: global reserved",
                "::ffff:0:0" to "::ffff:0.0.0.0: private unspecified = 0.0.0.0",
                "::ffff:8.8.8.8" to "::ffff:8.8.8.8: global = 8.8.8.8",
                "::ffff:10.0.0.1" to "::ffff:10.0.0.1: private = 10.0.0.1",
                "::ffff:127.0.0.1" to "::ffff:127.0.0.1: private loopback = 127.0.0.1",
                "::ffff:100.64.0.1" to "::ffff:100.64.0.1:  = 100.64.0.1",
                "::ffff:192.0.0.9" to "::ffff:192.0.0.9: global = 192.0.0.9",
                "::ffff:224.0.0.1" to "::ffff:224.0.0.1: global multicast = 224.0.0.1",
                "::ffff:169.254.1.1" to "::ffff:169.254.1.1: private link_local = 169.254.1.1",
                "::ffff:0.0.0.0" to "::ffff:0.0.0.0: private unspecified = 0.0.0.0",
                "::127.0.0.1" to "::7f00:1: global reserved",
                "::fffe:7f00:1" to "::fffe:7f00:1: global reserved",
                "64:ff9b::a00:1" to "64:ff9b::a00:1: global reserved",
                "64:ff9b:1::1" to "64:ff9b:1::1: private reserved",
                "64:ff9b:2::1" to "64:ff9b:2::1: global reserved",
                "100::1" to "100::1: private reserved",
                "100:0:0:1::1" to "100:0:0:1::1: global reserved",
                "2000::1" to "2000::1: global",
                "2001::1" to "2001::1: private",
                "2001:1::1" to "2001:1::1: global",
                "2001:1::2" to "2001:1::2: global",
                "2001:1::3" to "2001:1::3: private",
                "2001:3::1" to "2001:3::1: global",
                "2001:4:112::1" to "2001:4:112::1: global",
                "2001:4:113::1" to "2001:4:113::1: private",
                "2001:1f::1" to "2001:1f::1: private",
                "2001:20::1" to "2001:20::1: global",
                "2001:30::1" to "2001:30::1: global",
                "2001:40::1" to "2001:40::1: private",
                "2001:1ff::1" to "2001:1ff::1: private",
                "2001:200::1" to "2001:200::1: global",
                "2001:db8::1" to "2001:db8::1: private",
                "2001:4860:4860::8888" to "2001:4860:4860::8888: global",
                "2002:a00:1::1" to "2002:a00:1::1: private",
                "2002:808:808::1" to "2002:808:808::1: private",
                "3fff::1" to "3fff::1: private",
                "3fff:1000::1" to "3fff:1000::1: global",
                "4000::1" to "4000::1: global reserved",
                "fbff::1" to "fbff::1: global reserved",
                "fc00::1" to "fc00::1: private",
                "fd12:3456::1" to "fd12:3456::1: private",
                "fe00::1" to "fe00::1: global reserved",
                "fe7f::1" to "fe7f::1: global reserved",
                "fe80::1" to "fe80::1: private link_local",
                "fe80::1%en0" to "fe80::1%en0: private link_local",
                "febf::1" to "febf::1: private link_local",
                "fec0::1" to "fec0::1: global",
                "ff00::1" to "ff00::1: global multicast",
                "ff02::1" to "ff02::1: global multicast",
                "ff02::fb" to "ff02::fb: global multicast",
                "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff" to "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff: global multicast",
                "1:2:3:4:5:6:7:8" to "1:2:3:4:5:6:7:8: global reserved",
                "1:0:0:2:0:0:0:3" to "1:0:0:2::3: global reserved",
                "1:0:2:3:4:5:6:7" to "1:0:2:3:4:5:6:7: global reserved",
                "0:0:0:0:0:0:0:1" to "::1: private loopback reserved",
                "2001:DB8:0:0:0:0:0:1" to "2001:db8::1: private",
                "1::8" to "1::8: global reserved",
                "1:2:3:4:5:6:1.2.3.4" to "1:2:3:4:5:6:102:304: global reserved",
                "::1.2.3.4" to "::102:304: global reserved",
            )

        val NONE =
            listOf(
                "", "1.2.3", "1.2.3.4.5", "1.2.3.256", "01.2.3.4", "1.2.3.04", "0x7f.0.0.1", "127.1", "2130706433", "1.2.3.4 ", " 1.2.3.4",
                "1.2.3.-4", "1.2.3.٤", "1.2.3.4/32", "1..2.3", "1.2.3.0000", ":::", ":", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", ":1::",
                "1:::2", "12345::", "g::", "::1%", "::1%a%b", "fe80::1/64", "[::1]", "::1.2.3", "::1.2.3.4.5", "::01.2.3.4", "1:2:3:4:5:6:7:1.2.3.4",
                "::ffff:1.2.3.4:5", "1:2:3:4:5:6:7::8", "::١", "localhost", "example.com", "11111111111111111111111111111111111111111111111111",
            )

        val WHY =
            listOf(
                "IPv4 " + "" to "Address cannot be empty",
                "IPv4 " + "1.2.3" to "Expected 4 octets in '1.2.3'",
                "IPv4 " + "1.2.3.256" to "Octet 256 (> 255) not permitted in '1.2.3.256'",
                "IPv4 " + "01.2.3.4" to "Leading zeros are not permitted in '01' in '01.2.3.4'",
                "IPv4 " + "1.2.3." to "Empty octet not permitted in '1.2.3.'",
                "IPv4 " + "1.2.3.0000" to "At most 3 characters permitted in '0000' in '1.2.3.0000'",
                "IPv4 " + "1.2.3.x" to "Only decimal digits permitted in 'x' in '1.2.3.x'",
                "IPv4 " + "1.2.3.4/3" to "Unexpected '/' in '1.2.3.4/3'",
                "IPv6 " + "" to "Address cannot be empty",
                "IPv6 " + "1" to "At least 3 parts expected in '1'",
                "IPv6 " + "1:2:3:4:5:6:7" to "Exactly 8 parts expected without '::' in '1:2:3:4:5:6:7'",
                "IPv6 " + "1:2:3:4:5:6:7:8:9" to "Exactly 8 parts expected without '::' in '1:2:3:4:5:6:7:8:9'",
                "IPv6 " + "1::2::3" to "At most one '::' permitted in '1::2::3'",
                "IPv6 " + ":1:2:3:4:5:6:7" to "Leading ':' only permitted as part of '::' in ':1:2:3:4:5:6:7'",
                "IPv6 " + "1:2:3:4:5:6:7:" to "Trailing ':' only permitted as part of '::' in '1:2:3:4:5:6:7:'",
                "IPv6 " + ":1::2" to "Leading ':' only permitted as part of '::' in ':1::2'",
                "IPv6 " + "1::2:" to "Trailing ':' only permitted as part of '::' in '1::2:'",
                "IPv6 " + "1:2:3:4:5:6:7::8" to "Expected at most 7 other parts with '::' in '1:2:3:4:5:6:7::8'",
                "IPv6 " + "12345::" to "At most 4 characters permitted in '12345' in '12345::'",
                "IPv6 " + "g::" to "Only hex digits permitted in 'g' in 'g::'",
                "IPv6 " + "::1%" to "Invalid IPv6 address: \"'::1%'\"",
                "IPv6 " + "::1.2.3" to "Expected 4 octets in '1.2.3' in '::1.2.3'",
                "IPv6 " + "::1/3" to "Unexpected '/' in '::1/3'",
                "IPv6 " + "1111111111111111111111111111111111111111111111" to "At most 45 characters expected in '1111111111111111111111111111111111111111111111'",
                "IPv6 " + "11111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111" to "At most 45 characters expected in '111111111111111111111111111111111111111111111(11 chars elided)111111111111111111111111111111111111111111111'",
            )

        val NETWORKS =
            listOf(
                Triple("10.0.0.0/8", true, "10.0.0.0/8 255.0.0.0 10.255.255.255 private"),
                Triple("192.168.0.0/16", true, "192.168.0.0/16 255.255.0.0 192.168.255.255 private"),
                Triple("172.16.0.0/12", true, "172.16.0.0/12 255.240.0.0 172.31.255.255 private"),
                Triple("192.168.1.0/24", true, "192.168.1.0/24 255.255.255.0 192.168.1.255 private 254 192.168.1.1 192.168.1.254"),
                Triple("192.168.1.5", true, "192.168.1.5/32 255.255.255.255 192.168.1.5 private 1 192.168.1.5 192.168.1.5"),
                Triple("192.168.1.4/31", true, "192.168.1.4/31 255.255.255.254 192.168.1.5 private 2 192.168.1.4 192.168.1.5"),
                Triple("192.168.1.5/32", true, "192.168.1.5/32 255.255.255.255 192.168.1.5 private 1 192.168.1.5 192.168.1.5"),
                Triple("0.0.0.0/0", true, "0.0.0.0/0 0.0.0.0 255.255.255.255 global"),
                Triple("192.168.1.0/255.255.255.0", true, "192.168.1.0/24 255.255.255.0 192.168.1.255 private 254 192.168.1.1 192.168.1.254"),
                Triple("192.168.1.0/0.0.0.255", true, "192.168.1.0/24 255.255.255.0 192.168.1.255 private 254 192.168.1.1 192.168.1.254"),
                Triple("192.168.1.5/24", true, "! 192.168.1.5/24 has host bits set"),
                Triple("192.168.1.0/33", true, "! '192.168.1.0/33' does not appear to be an IPv4 or IPv6 network"),
                Triple("192.168.1.0/", true, "! '192.168.1.0/' does not appear to be an IPv4 or IPv6 network"),
                Triple("192.168.1.0/255.0.255.0", true, "! '192.168.1.0/255.0.255.0' does not appear to be an IPv4 or IPv6 network"),
                Triple("192.168.1.0/+8", true, "! '192.168.1.0/+8' does not appear to be an IPv4 or IPv6 network"),
                Triple("1.2.3.4/5/6", true, "! '1.2.3.4/5/6' does not appear to be an IPv4 or IPv6 network"),
                Triple("x", true, "! 'x' does not appear to be an IPv4 or IPv6 network"),
                Triple("::/0", true, "::/0 :: ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff global"),
                Triple("::1/128", true, "::1/128 ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff ::1 private loopback reserved 1 ::1 ::1"),
                Triple("fe80::/10", true, "fe80::/10 ffc0:: febf:ffff:ffff:ffff:ffff:ffff:ffff:ffff private link_local"),
                Triple("fe80::1/10", true, "! fe80::1/10 has host bits set"),
                Triple("fd00::/8", true, "fd00::/8 ff00:: fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff private"),
                Triple("2001:db8::/129", true, "! '2001:db8::/129' does not appear to be an IPv4 or IPv6 network"),
                Triple("::/255.0.0.0", true, "! '::/255.0.0.0' does not appear to be an IPv4 or IPv6 network"),
                Triple("100.64.0.0/10", true, "100.64.0.0/10 255.192.0.0 100.127.255.255 "),
                Triple("192.0.0.0/24", true, "192.0.0.0/24 255.255.255.0 192.0.0.255 private 254 192.0.0.1 192.0.0.254"),
                Triple("192.0.0.8/29", true, "192.0.0.8/29 255.255.255.248 192.0.0.15 private 6 192.0.0.9 192.0.0.14"),
                Triple("2001::/23", true, "2001::/23 ffff:fe00:: 2001:1ff:ffff:ffff:ffff:ffff:ffff:ffff private"),
                Triple("8.8.8.0/24", true, "8.8.8.0/24 255.255.255.0 8.8.8.255 global 254 8.8.8.1 8.8.8.254"),
                Triple("192.168.1.0/08", true, "! 192.168.1.0/8 has host bits set"),
                Triple("192.168.1.5/24", false, "192.168.1.0/24 255.255.255.0 192.168.1.255 private 254 192.168.1.1 192.168.1.254"),
                Triple("10.1.2.3/8", false, "10.0.0.0/8 255.0.0.0 10.255.255.255 private"),
                Triple("8.8.8.8/24", false, "8.8.8.0/24 255.255.255.0 8.8.8.255 global 254 8.8.8.1 8.8.8.254"),
                Triple("127.0.0.1/24", false, "127.0.0.0/24 255.255.255.0 127.0.0.255 private loopback 254 127.0.0.1 127.0.0.254"),
                Triple("169.254.3.4/24", false, "169.254.3.0/24 255.255.255.0 169.254.3.255 private link_local 254 169.254.3.1 169.254.3.254"),
                Triple("fe80::1/64", false, "fe80::/64 ffff:ffff:ffff:ffff:: fe80::ffff:ffff:ffff:ffff private link_local"),
                Triple("1.2.3.4/0", false, "0.0.0.0/0 0.0.0.0 255.255.255.255 global"),
            )
    }
}
