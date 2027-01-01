"""Finding players with SSDP (server/upnp/ssdp.py): which networks are searched, the search itself and what is heard. Every socket is a fake."""

import struct
import sys
import unittest
from unittest import mock

from server.upnp import ssdp


class Done(BaseException):
    """Ends a listener that would listen for ever."""


class Socket:
    """A socket that keeps what is done to it and answers with what it was given: bytes, or an error to raise."""

    def __init__(self, heard=(), refuses=(), name="192.168.1.5"):
        self.heard = list(heard)
        self.refuses = refuses
        self.name = name
        self.sent, self.options, self.bound, self.closed = [], [], None, False

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.closed = True

    def connect(self, to):
        if "connect" in self.refuses:
            raise OSError("no route")
        self.to = to

    def getsockname(self):
        return (self.name, 50000)

    def fileno(self):
        return 3

    def setsockopt(self, level, option, value):
        if option == ssdp.socket.IP_ADD_MEMBERSHIP and ssdp.socket.inet_ntoa(value[4:]) in self.refuses:
            raise OSError("no such network")
        self.options.append((option, value))

    def settimeout(self, _):
        pass

    def bind(self, to):
        if "bind" in self.refuses:
            raise OSError("address in use")
        self.bound = to

    def sendto(self, packet, to):
        self.sent.append((packet, to))

    def recvfrom(self, _):
        if not self.heard:
            raise Done
        said = self.heard.pop(0)
        if isinstance(said, BaseException):
            raise said
        return said, ("192.168.1.9", 1900)

    def close(self):
        self.closed = True


def notify(location="http://192.168.1.9:8050/d.xml", nts="ssdp:alive", first="NOTIFY * HTTP/1.1", nt="urn:x"):
    return f"{first}\r\nHOST: 239.255.255.250:1900\r\nLOCATION: {location}\r\nNT: {nt}\r\nNTS: {nts}\r\n\r\n".encode()


class AddressTest(unittest.TestCase):
    def test_the_address_the_system_would_use(self):
        s = Socket(name="192.168.7.7")
        with mock.patch.object(ssdp.socket, "socket", lambda *a: s):
            self.assertEqual(ssdp.local_ip_towards("192.168.7.1"), "192.168.7.7")
        self.assertEqual((s.to, s.sent, s.closed), (("192.168.7.1", 9), [], True))

    def test_without_a_route_it_is_this_machine(self):
        s = Socket(refuses=("connect",))
        with mock.patch.object(ssdp.socket, "socket", lambda *a: s):
            self.assertEqual(ssdp.local_ip_towards(), "127.0.0.1")
        self.assertTrue(s.closed)

    def test_the_interfaces_with_an_address(self):
        class Fcntl:
            @staticmethod
            def ioctl(_, request, req):
                name = req.rstrip(b"\0").decode()
                if name == "bare0":
                    raise OSError("no address")
                if request == ssdp._SIOCGIFADDR:
                    return b"\0" * 20 + ssdp.socket.inet_aton("192.168.1.5") + b"\0" * 232
                return b"\0" * 16 + struct.pack("H", ssdp._UP) + b"\0" * 238

        with (
            mock.patch.dict(sys.modules, {"fcntl": Fcntl}),
            mock.patch.object(ssdp.socket, "socket", lambda *a: Socket()),
            mock.patch.object(ssdp.socket, "if_nameindex", lambda: [(1, "bare0"), (2, "en0")]),
        ):
            self.assertEqual(ssdp._interfaces(), [("en0", "192.168.1.5", ssdp._UP)])
            self.assertEqual(ssdp.own_ips(), {"192.168.1.5", "127.0.0.1"})

    def test_a_system_that_cannot_be_asked(self):
        with mock.patch.dict(sys.modules, {"fcntl": None}), mock.patch.object(ssdp, "local_ip_towards", lambda *a: "192.168.1.5"):
            self.assertEqual(ssdp._interfaces(), [])
            self.assertEqual(ssdp.lan_ips(), ["192.168.1.5"])
            self.assertEqual(ssdp.own_ips(), {"127.0.0.1"})

    def test_only_the_networks_of_the_house(self):
        up = ssdp._UP
        there = [
            ("en1", "192.168.1.6", up),
            ("en0", "192.168.1.5", up),
            ("down0", "192.168.2.5", 0),
            ("lo0", "127.0.0.1", up | ssdp._LOOPBACK),
            ("utun0", "10.8.0.2", up | ssdp._POINT_TO_POINT),
            ("docker0", "172.17.0.1", up),
            ("en2", "169.254.3.3", up),
            ("en3", "8.8.4.4", up),
            ("en4", "10.0.0.5", up),
        ]
        with mock.patch.object(ssdp, "_interfaces", lambda: there), mock.patch.object(ssdp, "local_ip_towards", lambda *a: "192.168.1.5"):
            self.assertEqual(ssdp.lan_ips(), ["192.168.1.5", "10.0.0.5"], "one for each network, the default route's first")


class SearchTest(unittest.TestCase):
    def search(self, s, **args):
        ticks = iter(range(100))
        with mock.patch.object(ssdp.socket, "socket", lambda *a: s), mock.patch.object(ssdp.time, "time", lambda: next(ticks) * 0.5):
            return ssdp.msearch("urn:x:renderer", timeout=3.0, **args)

    def test_who_answers(self):
        first, second = (b"HTTP/1.1 200 OK\r\nLocation: http://" + where + b"/d.xml\r\n\r\n" for where in (b"a", b"b"))
        s = Socket([first, TimeoutError(), b"HTTP/1.1 200 OK\r\nST: x\r\n\r\n", second, OSError("gone"), first.replace(b"//a", b"//c")])
        self.assertEqual(self.search(s, source_ip="192.168.1.5"), {"http://a/d.xml", "http://b/d.xml"}, "what was found stays when the network fails")
        self.assertEqual(s.bound, ("192.168.1.5", 0))
        self.assertEqual([to for _, to in s.sent], [ssdp.GROUP, ssdp.GROUP])
        self.assertIn(b"ST: urn:x:renderer\r\n", s.sent[0][0])
        self.assertIn(b"MX: 2\r\n", s.sent[0][0])
        self.assertTrue(s.closed)

    def test_the_search_ends_after_its_time(self):
        s = Socket([TimeoutError()] * 20)
        with mock.patch.object(ssdp, "local_ip_towards", lambda *a: "192.168.1.5"):
            self.assertEqual(self.search(s), set())
        self.assertEqual(s.bound, ("192.168.1.5", 0))
        self.assertTrue(s.heard, "it stopped by the clock")
        self.assertTrue(s.closed)


class ListenerTest(unittest.TestCase):
    def listen(self, s, source="192.168.1.5", on_alive=None):
        heard, said, slept = [], [], []
        listener = ssdp.NotifyListener(on_alive or (lambda *a: heard.append(a)), source)
        with (
            mock.patch.object(ssdp.socket, "socket", lambda *a: s),
            mock.patch.object(ssdp.time, "sleep", slept.append),
            mock.patch("builtins.print", lambda *a: said.append(" ".join(a))),
        ):
            try:
                listener.run()
            except Done:
                pass
        return listener, heard, said, slept

    def test_only_those_who_say_they_are_there(self):
        s = Socket(
            [
                notify(),
                notify(first="HTTP/1.1 200 OK"),
                notify(nts="ssdp:byebye"),
                b"NOTIFY * HTTP/1.1\r\nNT: urn:x\r\nNTS: ssdp:alive\r\n\r\n",
                OSError("broken"),
                notify("http://192.168.1.8/d.xml", "SSDP:Alive"),
            ]
        )
        _, heard, _, slept = self.listen(s)
        self.assertEqual(heard, [("http://192.168.1.9:8050/d.xml", "urn:x"), ("http://192.168.1.8/d.xml", "urn:x")])
        self.assertEqual(slept, [1], "a broken socket is not asked again at once")
        self.assertEqual(s.bound, ("", 1900))

    def test_a_callback_that_fails_does_not_end_the_listening(self):
        calls = []

        def fails(*a):
            calls.append(a)
            raise ValueError("boom")

        _, _, said, _ = self.listen(Socket([notify(), notify()]), on_alive=fails)
        self.assertEqual(len(calls), 2)
        self.assertEqual(said, ["  SSDP callback failed: boom"] * 2)

    def test_one_network_that_refuses_does_not_stop_the_others(self):
        s = Socket(refuses=("10.0.0.5",))
        with mock.patch.object(ssdp, "lan_ips", lambda: ["10.0.0.5", "192.168.1.5"]):
            listener, *_ = self.listen(s, source=None)
        joined = [ssdp.socket.inet_ntoa(v[4:]) for o, v in s.options if o == ssdp.socket.IP_ADD_MEMBERSHIP]
        self.assertEqual(joined, ["192.168.1.5"])
        self.assertEqual((listener.error, s.closed), ("", False))

    def test_says_why_it_cannot_listen(self):
        for refuses in (("bind",), ("192.168.1.5",)):
            with self.subTest(refuses=refuses):
                s = Socket(refuses=refuses)
                listener, _, said, _ = self.listen(s)
                self.assertTrue(listener.error.startswith("SSDP listener unavailable: "), listener.error)
                self.assertEqual(said, [f"  {listener.error}"])
                self.assertTrue(s.closed)


if __name__ == "__main__":
    unittest.main()
