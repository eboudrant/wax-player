"""The server says where it is, in Bonjour's own packets (server/bonjour.py). Nothing is sent to a network."""

import socket
import struct
import unittest
from unittest import mock

from server import bonjour, config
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

    def test_only_the_right_kind_of_question_is_answered(self):
        for name, kind in ((SERVICE, A), (self.b.instance, A), (self.b.host, SRV), (bonjour.ALL_SERVICES, A)):
            self.assertFalse(self.asks((name, kind)), (name, kind))
        for name, kind in ((SERVICE, ANY), (self.b.instance, SRV), (self.b.instance, TXT), (self.b.host, ANY), (bonjour.ALL_SERVICES, ANY)):
            self.assertTrue(self.asks((name, kind)), (name, kind))

    def test_a_name_too_long_to_be_one(self):
        with self.assertRaisesRegex(ValueError, "no name"):
            bonjour.read_query(struct.pack("!6H", 0, 0, 1, 0, 0, 0) + b"\x40" + b"x" * 64 + b"\0\0\x0c\0\x01")

    def test_a_name_that_goes_on_twice(self):
        head = struct.pack("!6H", 0, 0, 3, 0, 0, 0)
        tail = struct.pack("!2H", ANY, IN)
        first = head + bonjour._name((b"local",)) + tail  # at 12
        second = len(first)
        packet = first + b"\x01a\xc0\x0c" + tail
        third = len(packet)
        packet += b"\x01b\xc0" + bytes([second]) + tail
        asked, _ = bonjour.read_query(packet)
        self.assertEqual(asked[2].name, (b"b", b"a", b"local"))
        self.assertEqual(bonjour._read_name(packet, third)[1], third + 4, "it ends after the first leap")

    def test_other_things_one_knows_say_nothing_about_us(self):
        data = bonjour._name(self.b.instance)
        other = bonjour._name((b"_http", b"_tcp", b"local")) + struct.pack("!2HIH", PTR, IN, 100, len(data)) + data
        packet = struct.pack("!6H", 0, 0, 1, 1, 0, 0) + bonjour._name(SERVICE) + struct.pack("!2H", PTR, IN) + other
        self.assertTrue(self.b.concerns(*bonjour.read_query(packet)))

    def test_asked_for_all_services(self):
        said = self.b.answer([bonjour.Question(bonjour.ALL_SERVICES, PTR)], "192.168.1.5")
        self.assertEqual(struct.unpack_from("!6H", said)[3], 5)
        name, at = bonjour._read_name(said, 12)
        self.assertEqual(name, bonjour.ALL_SERVICES)
        self.assertEqual(bonjour._read_name(said, at + 10)[0], SERVICE)
        self.assertEqual(said[-4:], socket.inet_aton("192.168.1.5"))


class Done(BaseException):
    pass


class Wire(Heard):
    """A fake network socket: what is heard comes from a list, in which a function is something that happens."""

    def __init__(self, heard=(), refuses=()):
        super().__init__()
        self.heard, self.refuses = list(heard), refuses
        self.options, self.bound, self.closed = [], None, False

    def setsockopt(self, level, option, value):
        if option == socket.IP_ADD_MEMBERSHIP and socket.inet_ntoa(value[4:]) in self.refuses:
            raise OSError("no such network")
        if option == socket.IP_MULTICAST_IF and socket.inet_ntoa(value) in self.refuses:
            raise OSError("that network is gone")
        self.options.append((level, option, value))

    def bind(self, to):
        self.bound = to

    def settimeout(self, _):
        pass

    def recvfrom(self, _):
        if not self.heard:
            raise Done
        next_ = self.heard.pop(0)
        if callable(next_):
            next_()
            raise TimeoutError
        if isinstance(next_, BaseException):
            raise next_
        return next_

    def close(self):
        self.closed = True


class Waits:
    """The event that stops the thread, which waits no time."""

    def __init__(self):
        self.waited, self.stopped = [], False

    def wait(self, seconds):
        self.waited.append(seconds)
        return self.stopped

    def is_set(self):
        return self.stopped

    def set(self):
        self.stopped = True


def gone(packet):
    return {r[1] for r in records(packet).values()} == {0}


class NetworkTest(unittest.TestCase):
    def setUp(self):
        self.b = Bonjour("Music-NAS", 8780, "dev")
        self.b._ips = ["192.168.1.5", "10.0.0.5"]

    def open(self, wire, platform="darwin"):
        with mock.patch.object(bonjour.socket, "socket", lambda *a: wire), mock.patch.object(bonjour.sys, "platform", platform):
            return self.b._open()

    def test_the_port_is_shared_and_every_network_joined(self):
        wire = Wire(refuses=("10.0.0.5",))
        self.assertIs(self.open(wire), wire)
        self.assertEqual(wire.bound, ("", 5353))
        self.assertIn((socket.SOL_SOCKET, socket.SO_REUSEADDR, 1), wire.options)
        self.assertEqual([socket.inet_ntoa(v[4:]) for _, o, v in wire.options if o == socket.IP_ADD_MEMBERSHIP], ["192.168.1.5"])
        self.assertFalse(wire.closed)

    def test_on_linux_only_what_is_sent_to_the_group(self):
        wire = Wire()
        self.open(wire, "linux")
        self.assertEqual(wire.bound, ("224.0.0.251", 5353))

    def test_where_there_is_no_port_to_share(self):
        wire = Wire()
        with mock.patch.object(bonjour, "socket", mock.Mock(wraps=socket, spec=[n for n in dir(socket) if n != "SO_REUSEPORT"])) as plain:
            for name in ("AF_INET", "SOCK_DGRAM", "IPPROTO_UDP", "IPPROTO_IP", "SOL_SOCKET", "SO_REUSEADDR", "IP_MULTICAST_TTL", "IP_ADD_MEMBERSHIP"):
                setattr(plain, name, getattr(socket, name))
            plain.socket = lambda *a: wire
            plain.inet_aton = socket.inet_aton
            self.b._open()
        self.assertEqual([o for level, o, _ in wire.options if level == socket.SOL_SOCKET], [socket.SO_REUSEADDR])

    def test_no_network_takes_part(self):
        wire = Wire(refuses=("192.168.1.5", "10.0.0.5"))
        with self.assertRaisesRegex(OSError, "no network"):
            self.open(wire)
        self.assertTrue(wire.closed)

    def test_each_network_is_told_its_own_address(self):
        wire = Wire()
        self.b._tell(wire, self.b.announcement)
        self.assertEqual([records(p)[self.b.host, A][2] for p, _ in wire.sent], [socket.inet_aton("192.168.1.5"), socket.inet_aton("10.0.0.5")])
        wire = Wire(refuses=("192.168.1.5",))
        self.b._tell(wire, self.b.announcement)
        self.assertEqual(len(wire.sent), 1, "the network that is still there")

    def serve(self, wire, clock=lambda: 0.0, ips=None):
        self.b._stopped = waits = Waits()
        with (
            mock.patch.object(bonjour.time, "monotonic", clock),
            mock.patch.object(bonjour.ssdp, "lan_ips", lambda: ips or self.b._ips),
        ):
            self.b._serve(wire)
        return waits

    def test_says_it_twice_then_listens(self):
        now = [10.0]
        wire = Wire([(query((SERVICE, PTR)), ("192.168.1.9", 5353)), lambda: self.b._stopped.set()])
        waits = self.serve(wire, lambda: now[0])
        self.assertEqual(waits.waited, [0, 1])
        self.assertEqual(len(wire.sent), 6, "twice on two networks, then the answer on both")

    def test_stopped_before_it_said_anything(self):
        wire = Wire()
        self.b._stopped.set()
        self.b._serve(wire)
        self.assertEqual(wire.sent, [])

    def test_looks_again_for_new_addresses(self):
        now = [0.0]

        def later():
            now[0] += bonjour.LOOK_AGAIN

        wire = Wire([later, later])
        answers = [list(self.b._ips), ["192.168.1.6"]]
        self.b._stopped = Waits()
        with (
            mock.patch.object(bonjour.time, "monotonic", lambda: now[0]),
            mock.patch.object(bonjour.ssdp, "lan_ips", lambda: answers.pop(0)),
        ):
            self.b._serve(wire)  # returns, without an end of its own
        self.assertEqual((wire.heard, answers), ([], []), "once the same, then another")

    def run_it(self, opens, said=None):
        self.b._stopped = waits = Waits()
        said = [] if said is None else said

        def opened():
            what = opens.pop(0)
            if callable(what):
                return what()
            raise what

        with (
            mock.patch.object(self.b, "_open", opened),
            mock.patch.object(bonjour.ssdp, "lan_ips", lambda: ["192.168.1.5"]),
            mock.patch.object(bonjour.time, "monotonic", lambda: 0.0),
            mock.patch("builtins.print", said.append),
        ):
            self.b.run()
        return waits, said

    def test_says_goodbye_when_it_stops(self):
        wire = Wire([lambda: self.b._stopped.set()])
        self.run_it([lambda: wire])
        self.assertTrue(gone(wire.sent[-1][0]))
        self.assertFalse(gone(wire.sent[0][0]))
        self.assertTrue(wire.closed)

    def test_says_once_that_it_cannot_be_found_and_tries_again(self):
        wire = Wire([lambda: self.b._stopped.set()])
        waits, said = self.run_it([OSError("in use"), OSError("in use"), lambda: wire])
        self.assertEqual(said, ["  clients will not find this server by themselves: in use"])
        self.assertEqual(waits.waited[:2], [bonjour.LOOK_AGAIN] * 2)
        self.assertTrue(wire.sent)

    def test_a_socket_that_fails_is_opened_anew(self):
        bad = Wire([OSError("network down")])
        good = Wire([lambda: self.b._stopped.set()])
        waits, said = self.run_it([lambda: bad, lambda: good])
        self.assertEqual(said, ["  Bonjour: network down"])
        self.assertIn(bonjour.LOOK_AGAIN, waits.waited)
        self.assertTrue(bad.closed and good.closed)
        self.assertFalse(any(gone(p) for p, _ in bad.sent))

    def test_new_addresses_open_a_new_socket_without_goodbye(self):
        first, second = Wire(), Wire([lambda: self.b._stopped.set()])
        serves = []

        def serve(s):
            serves.append(s)
            if s is second:
                self.b._stopped.set()

        with mock.patch.object(self.b, "_serve", serve):
            self.run_it([lambda: first, lambda: second])
        self.assertEqual(serves, [first, second])
        self.assertEqual(first.sent, [])
        self.assertTrue(second.sent and all(gone(p) for p, _ in second.sent))


class StartTest(unittest.TestCase):
    def test_started_and_stopped(self):
        made = []

        class Fake(Bonjour):
            def start(self):
                made.append(self)

            def join(self, timeout=None):
                self.joined = timeout

        with (
            mock.patch.object(bonjour, "Bonjour", Fake),
            mock.patch.object(bonjour, "_running", None),
            mock.patch.object(config, "HTTP_PORT", 8790),
            mock.patch.object(config, "VERSION", "26.1.0"),
            mock.patch.object(bonjour.socket, "gethostname", lambda: "nas.local"),
        ):
            with mock.patch.object(config, "BONJOUR", False):
                bonjour.start()
                bonjour.stop()
                self.assertEqual(made, [])
            with mock.patch.object(config, "BONJOUR", True):
                bonjour.start()
            self.assertEqual(made[0].instance[0], b"wax-player on nas (8790)")
            self.assertEqual(made[0].about, ["api=1", "version=26.1.0"])
            bonjour.stop()
            self.assertTrue(made[0]._stopped.is_set())
            self.assertEqual(made[0].joined, 2)


if __name__ == "__main__":
    unittest.main()
