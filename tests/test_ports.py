"""The ports of the tests' own servers (ports.py): one that a running test has picked is nobody else's, also before its server takes it."""

import socket
import subprocess
import sys
import unittest
from pathlib import Path
from unittest import mock

import ports


class PortsTest(unittest.TestCase):
    def test_a_port_picked_by_another_test_is_not_given_until_that_test_ends(self):
        first = ports.free_port()
        with mock.patch.object(ports, "FIRST", first + 1), mock.patch.object(ports, "LAST", first + 5):  # four ports to choose from
            pick = f"import ports, sys; ports.FIRST, ports.LAST = {ports.FIRST}, {ports.LAST}; print(*ports.free_ports(3), flush=True); sys.stdin.read()"
            other = subprocess.Popen([sys.executable, "-c", pick], cwd=Path(__file__).parent, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
            theirs = {int(n) for n in other.stdout.readline().split()}
            ours = ports.free_ports(4)
            other.communicate()
            self.assertTrue(theirs)
            self.assertFalse(theirs & set(ours), "picked twice")
            self.assertLessEqual(theirs, {*ports.free_ports(4)}, "let go of at its end")

    def test_never_one_the_system_gives_by_itself_nor_one_in_use(self):
        with socket.socket() as s:
            s.bind(("127.0.0.1", ports.free_port()))
            taken = s.getsockname()[1]
            with mock.patch.object(ports, "FIRST", taken), mock.patch.object(ports, "LAST", taken + 1):
                self.assertEqual(ports.free_ports(1), [])
        self.assertLess(ports.LAST, 32768)


if __name__ == "__main__":
    unittest.main()
