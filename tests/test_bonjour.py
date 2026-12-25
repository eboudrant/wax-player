"""The server says where it is, in Bonjour's own packets (server/bonjour.py). Nothing is sent to a network."""

import socket
import struct
import unittest

from server import bonjour
from server.bonjour import ANY, IN, PTR, SERVICE, SRV, TXT, A, Bonjour


def query(*questions, known=(), number=0):
    packet = struct.pack("!6H", number, 0, len(questions), len(known), 0, 0)
    for name, kind in questions:
        packet += bonjour._name(name) + struct.pack("!2H", kind, IN)
    for name, ttl in known:
        data = bonjour._name(name)
        packet += bonjour._name(SERVICE) + struct.pack("!2HIH", PTR, IN, ttl, len(data)) + data
    return packet


def records(packet):
    """{kind: (name, class, ttl, data)} of an answer."""
    _, _, questions, answers, _, _ = struct.unpack_from("!6H", packet)
    at, out = 12, {}
    for _ in range(questions):
        at = bonjour._read_name(packet, at)[1] + 4
    for _ in range(answers):
        name, at = bonjour._read_name(packet, at)
        kind, klass, ttl, size = struct.unpack_from("!2HIH", packet, at)
        out[name, kind] = (klass, ttl, packet[at + 10 : at + 10 + size])
        at += 10 + size
    assert at == len(packet)
    return out


class Heard:
    """A socket that keeps what is sent."""

    def __init__(self):
        self.sent = []

    def setsockopt(self, *_):
        pass

    def sendto(self, packet, to):
        self.sent.append((packet, to))


class BonjourTest(unittest.TestCase):
    def setUp(self):
        self.b = Bonjour("Music-NAS.local", 8780, "26.12.0")
        self.b._ips = ["192.168.1.5"]
        self.mine = tuple(label.lower() for label in self.b.instance)

    def asks(self, *questions, **more):
        return self.b.concerns(*bonjour.read_query(query(*questions, **more)))

    def test_says_where_it_is(self):
        said = records(self.b.announcement("192.168.1.5"))
        self.assertEqual(self.b.instance[0], b"wax-player on Music-NAS")
        self.assertEqual(said[SERVICE, PTR][2], bonjour._name(self.b.instance))
        _, _, port = struct.unpack_from("!3H", said[self.mine, SRV][2])
        self.assertEqual(port, 8780)
        self.assertEqual(said[self.mine, TXT][2], b"\x05api=1\x0fversion=26.12.0")
        self.assertEqual(said[self.b.host, A][2], socket.inet_aton("192.168.1.5"))

    def test_says_when_it_goes(self):
        self.assertEqual({r[1] for r in records(self.b.announcement("192.168.1.5", 0)).values()}, {0})

    def test_two_on_one_machine(self):
        other = Bonjour("Music-NAS", 8790, "dev")
        self.assertNotEqual(other.instance, self.b.instance)
        self.assertNotEqual(other.host, self.b.host)

    def test_names_that_are_hard(self):
        self.assertLessEqual(len(Bonjour("é" * 60, 8790, "dev").instance[0]), 63)
        Bonjour("é" * 60, 8790, "dev").instance[0].decode()
        self.assertEqual(Bonjour("", 8780, "dev").instance[0], b"wax-player on this computer")
        self.assertEqual(Bonjour("音楽", 8780, "dev").host[0], b"wax-player-server-8780")

    def test_answers_for_itself_only(self):
        self.assertTrue(self.asks((SERVICE, PTR)))
        self.assertTrue(self.asks(((b"_WAX-Player", b"_TCP", b"Local"), PTR)))
        self.assertTrue(self.asks((self.b.instance, ANY)))
        self.assertTrue(self.asks((self.b.host, A)))
        self.assertTrue(self.asks((bonjour.ALL_SERVICES, PTR)))
        self.assertFalse(self.asks(((b"_http", b"_tcp", b"local"), PTR)))
        self.assertFalse(self.asks(((b"music-nas", b"local"), A)))
        self.assertFalse(self.asks((self.b.host, 28)))

    def test_not_to_one_who_knows(self):
        self.assertFalse(self.asks((SERVICE, PTR), known=[(self.b.instance, 100)]))
        self.assertTrue(self.asks((SERVICE, PTR), known=[(self.b.instance, 20)]))
        self.assertTrue(self.asks((SERVICE, PTR), known=[((b"another", *SERVICE), 100)]))

    def test_tells_everyone_once_a_second(self):
        s = Heard()
        for _ in range(3):
            self.b._hear(s, query((SERVICE, PTR)), ("192.168.1.9", 5353))
        self.assertEqual([to for _, to in s.sent], [bonjour.GROUP])

    def test_plain_dns_gets_its_own_answer(self):
        s = Heard()
        self.b._hear(s, query((SERVICE, PTR), number=77), ("192.168.1.9", 40000))
        packet, to = s.sent[0]
        self.assertEqual(to, ("192.168.1.9", 40000))
        self.assertEqual(struct.unpack_from("!3H", packet), (77, 0x8400, 1))
        self.assertEqual({(r[0], r[1]) for r in records(packet).values()}, {(IN, 10)})

    def test_one_who_cannot_be_reached_stops_nothing(self):
        class Refuses(Heard):
            def sendto(self, packet, to):
                raise OSError("no route")

        self.b._hear(Refuses(), query((SERVICE, PTR)), ("192.168.1.9", 40000))

    def test_nothing_to_the_internet(self):
        s = Heard()
        self.b._hear(s, query((SERVICE, PTR)), ("8.8.8.8", 40000))
        self.assertEqual(s.sent, [])

    def test_nonsense(self):
        s = Heard()
        good = query((SERVICE, PTR))
        loop = struct.pack("!6H", 0, 0, 1, 0, 0, 0) + b"\xc0\x0c" + struct.pack("!2H", PTR, IN)
        for packet in (b"", b"\0" * 5, good[:20], good[:-3], loop, self.b.announcement("192.168.1.5"), b"\xff" * 40):
            self.b._hear(s, packet, ("192.168.1.9", 5353))
        self.assertEqual(s.sent, [])

    def test_a_name_that_goes_on_earlier_in_the_packet(self):
        first = bonjour._name(SERVICE)
        packet = struct.pack("!6H", 0, 0, 2, 0, 0, 0) + first + struct.pack("!2H", ANY, IN) + b"\x01x\xc0\x0c" + struct.pack("!2H", ANY, IN)
        asked, _ = bonjour.read_query(packet)
        self.assertEqual(asked[1].name, (b"x", *SERVICE))


if __name__ == "__main__":
    unittest.main()
