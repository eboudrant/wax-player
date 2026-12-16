"""Which networks are searched for players: the house's, not a VPN's or Docker's (a NAS often has all three)."""

import socket
import unittest
from unittest import mock

from server import renderers
from server.upnp import ssdp

UP, MULTICAST = ssdp._UP, 0x1000
NAS = [
    ("lo", "127.0.0.1", UP | ssdp._LOOPBACK),
    ("eth0", "192.168.1.20", UP | MULTICAST),
    ("tun0", "10.138.0.5", UP | ssdp._POINT_TO_POINT | MULTICAST),
    ("docker0", "172.17.0.1", UP | MULTICAST),
    ("docker-3f2a", "172.18.0.1", UP | MULTICAST),
    ("br-91c2", "172.19.0.1", UP | MULTICAST),
    ("eth1", "169.254.7.7", UP | MULTICAST),
    ("eth2", "192.168.9.9", MULTICAST),
]


class LanTest(unittest.TestCase):
    def ips(self, interfaces, preferred):
        with mock.patch.object(ssdp, "_interfaces", return_value=interfaces), mock.patch.object(ssdp, "local_ip_towards", return_value=preferred):
            return ssdp.lan_ips()

    def test_a_nas_whose_default_route_is_a_vpn(self):
        self.assertEqual(self.ips(NAS, "10.138.0.5"), ["192.168.1.20"])

    def test_two_networks_the_default_one_first(self):
        two = [("eth0", "192.168.1.20", UP), ("wlan0", "10.0.0.7", UP)]
        self.assertEqual(self.ips(two, "10.0.0.7"), ["10.0.0.7", "192.168.1.20"])

    def test_a_cable_and_wifi_on_one_network(self):
        both = [("en0", "192.168.1.20", UP), ("en1", "192.168.1.33", UP)]
        self.assertEqual(self.ips(both, "192.168.1.33"), ["192.168.1.33"])

    def test_the_systems_choice_when_nothing_else_is_known(self):
        self.assertEqual(self.ips([], "192.168.1.5"), ["192.168.1.5"])  # Windows
        self.assertEqual(self.ips([NAS[0], NAS[2]], "10.138.0.5"), ["10.138.0.5"])  # only a VPN

    def test_this_machine(self):
        for ip in ssdp.lan_ips():
            socket.inet_aton(ip)
        self.assertTrue(all(len(i) == 3 for i in ssdp._interfaces()))

    def test_every_network_is_searched(self):
        asked, swept = [], []
        with (
            mock.patch.object(ssdp, "lan_ips", return_value=["10.0.0.7", "192.168.1.20"]),
            mock.patch.object(ssdp, "msearch", lambda st, timeout, source_ip: asked.append(source_ip) or {f"http://{source_ip}/d.xml"}),
            mock.patch.object(renderers, "streammagic_sweep", lambda ip: swept.append(ip) or set()),
            mock.patch.object(renderers, "load_settings", return_value={}),
            mock.patch.object(renderers, "add_location") as add,
        ):
            renderers.search()
        self.assertEqual((sorted(asked), swept), (["10.0.0.7", "192.168.1.20"],) * 2)
        self.assertEqual({c.args[0] for c in add.call_args_list}, {"http://10.0.0.7/d.xml", "http://192.168.1.20/d.xml"})

    def test_listening_goes_on_when_one_network_refuses(self):
        def refuse(*args):
            if args[2].endswith(socket.inet_aton("10.0.0.7")):
                raise OSError("no such device")

        s = mock.Mock(setsockopt=mock.Mock(side_effect=refuse))
        ssdp.NotifyListener._join(s, ["10.0.0.7", "192.168.1.20"])
        with self.assertRaises(OSError):
            ssdp.NotifyListener._join(s, ["10.0.0.7"])


if __name__ == "__main__":
    unittest.main()
