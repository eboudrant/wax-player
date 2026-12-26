"""Many connections at the same moment (the covers of a page, several clients): none waits because of the others."""

import socket
import unittest
from pathlib import Path

from server.handler import Handler, Server

AT_ONCE = 60


class ManyConnectionsTest(unittest.TestCase):
    def test_they_are_let_in_while_the_server_is_busy(self):
        with Server(("127.0.0.1", 0), Handler) as httpd:  # it takes none yet: as busy as it can be
            late = 0
            for _ in range(AT_ONCE):
                s = socket.socket()
                self.addCleanup(s.close)
                s.settimeout(0.5)
                try:
                    s.connect(httpd.server_address)
                except OSError:
                    late += 1
                    break
            self.assertEqual(late, 0)

    def test_the_app_uses_it(self):
        said = (Path(__file__).parent.parent / "server.py").read_text()
        self.assertIn('Server(("0.0.0.0", config.HTTP_PORT), Handler)', said)
        self.assertNotIn("ThreadingHTTPServer", said)


if __name__ == "__main__":
    unittest.main()
