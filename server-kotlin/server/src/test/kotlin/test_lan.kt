/** Which networks are searched for players: the house's, not a VPN's or Docker's (a NAS often has all three). */
package test_lan

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.ssdp
import testing.*

val UP = ssdp._UP; val MULTICAST = 0x1000
val NAS = mutableListOf(
    Triple("lo", "127.0.0.1", UP or ssdp._LOOPBACK),
    Triple("eth0", "192.168.1.20", UP or MULTICAST),
    Triple("tun0", "10.138.0.5", UP or ssdp._POINT_TO_POINT or MULTICAST),
    Triple("docker0", "172.17.0.1", UP or MULTICAST),
    Triple("docker-3f2a", "172.18.0.1", UP or MULTICAST),
    Triple("br-91c2", "172.19.0.1", UP or MULTICAST),
    Triple("eth1", "169.254.7.7", UP or MULTICAST),
    Triple("eth2", "192.168.9.9", MULTICAST),
)


class LanTest : TestCase() {
    fun ips(interfaces: List<Any?>, preferred: String): List<String> {
        patch(ssdp, "_interfaces", returnValue = interfaces) { patch(ssdp, "localIpTowards", returnValue = preferred) {
            return ssdp.lanIps()
        } }
    }

    @Test fun test_a_nas_whose_default_route_is_a_vpn() {
        assertEqual(ips(NAS, "10.138.0.5"), listOf("192.168.1.20"))
    }

    @Test fun test_two_networks_the_default_one_first() {
        val two = mutableListOf(Triple("eth0", "192.168.1.20", UP), Triple("wlan0", "10.0.0.7", UP))
        assertEqual(ips(two, "10.0.0.7"), listOf("10.0.0.7", "192.168.1.20"))
    }

    @Test fun test_a_cable_and_wifi_on_one_network() {
        val both = mutableListOf(Triple("en0", "192.168.1.20", UP), Triple("en1", "192.168.1.33", UP))
        assertEqual(ips(both, "192.168.1.33"), listOf("192.168.1.33"))
    }

    @Test fun test_the_systems_choice_when_nothing_else_is_known() {
        assertEqual(ips(listOf<Any?>(), "192.168.1.5"), listOf("192.168.1.5"))  // Windows
        assertEqual(ips(listOf(NAS[0], NAS[2]), "10.138.0.5"), listOf("10.138.0.5"))  // only a VPN
    }

    @Test fun test_this_machine() {
        for (ip in ssdp.lanIps()) {
            socket.inetAton(ip)
        }
        assertTrue(ssdp._interfaces().all { i -> len(i) == 3 })
    }

    @Test fun test_every_network_is_searched() {
        val asked = sharedList<Any?>(); val swept = sharedList<Any?>()
        val add = patch(
            ssdp, "lanIps", returnValue = listOf("10.0.0.7", "192.168.1.20")) { patch(
            ssdp, "msearch", { st: Any?, timeout: Any?, sourceIp: Any? -> asked.add(sourceIp); mutableSetOf("http://${s(sourceIp)}/d.xml") }) { patch(
            renderers, "streammagicSweep", { ip: Any? -> swept.add(ip); mutableSetOf<String>() }) { patch(
            renderers, "loadSettings", returnValue = dictOf()) { patch(
            renderers, "addLocation") { add ->
            renderers.search()
            add
        } } } } }
        assertEqual(Pair(asked.toList().sorted(), swept.toList()), listOf(listOf("10.0.0.7", "192.168.1.20")) * 2)
        assertEqual(add.callArgsList.map { c -> c.args[0] }.toMutableSet(), mutableSetOf("http://10.0.0.7/d.xml", "http://192.168.1.20/d.xml"))
    }

    @Test fun test_listening_goes_on_when_one_network_refuses() {
        fun refuse(level: Any?, name: Any?, value: Any?) {
            if ((value as ByteArray).endsWith(socket.inetAton("10.0.0.7"))) {
                throw OSError("no such device")
            }
        }

        val s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        addCleanup { s.close() }
        val listener = ssdp.NotifyListener({ _, _ -> })
        patch(s, "setsockopt", sideEffect = ::refuse) {
            listener._join(s, listOf("10.0.0.7", "192.168.1.20"))
            assertRaises<OSError> {
                listener._join(s, listOf("10.0.0.7"))
            }
        }
    }
}
