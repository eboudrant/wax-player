"""What plays, sent when it changes: server/events.py and GET /api/events."""

import http.client
import http.server
import json
import threading
import unittest
from unittest import mock

from server import events, player
from server.handler import Handler


class Gone(Exception):
    pass


class EventsTest(unittest.TestCase):
    def sent(self, states: dict, until: float, every: float = 10) -> list:
        """The times something was sent at. `states`: what changes, by the second it changes at."""
        clock, state, out = [0.0], {"playing": True, "position": 0.0, "title": "One", "sleep": None}, []
        started = [0.0, 0.0]  # the place in the track, and since when

        def look():
            if clock[0] in states:
                new = states[clock[0]]
                state.update(new)
                started[:] = [new.get("position", started[0] + clock[0] - started[1]), clock[0]]
            state["position"] = started[0] + (clock[0] - started[1] if state["playing"] else 0)
            state["server_time"] = clock[0]
            return dict(state)

        def wait(seconds):
            clock[0] += seconds
            if clock[0] > until:
                raise Gone

        with self.assertRaises(Gone):
            events.stream(look, lambda b: out.append((clock[0], json.loads(b.removeprefix(b"data: ")))), every, lambda: clock[0], wait)
        return [at for at, _ in out]

    def test_one_at_once_then_one_from_time_to_time(self):
        self.assertEqual(self.sent({}, 25), [0, 10, 20])

    def test_a_change_is_sent_when_it_is_seen(self):
        self.assertEqual(self.sent({3: {"title": "Two"}, 4: {"playing": False}}, 12), [0, 3, 4])

    def test_a_seek_is_sent_and_the_time_that_passes_is_not(self):
        self.assertEqual(self.sent({3: {"position": 90.0}, 5: {"position": 92.5}}, 9), [0, 3])

    def test_the_sleep_timer_is_not_sent_every_second(self):
        def left(n, after=None):
            return {"sleep": {"after": after, "left": n}}

        states = {2: left(60), 3: left(59), 4: left(None, "album"), 5: {"sleep": None}}
        self.assertEqual(self.sent(states, 9), [0, 2, 4, 5])

    def test_the_precise_position_is_sent_as_it_gets_known(self):
        spreads = (None, 0.9, 0.45, 0.4, 0.15, 0.12, 0.06, 0.05, 0.05)
        states = {n: {"clock": spread and {"position": 0, "at": 0, "spread": spread}} for n, spread in enumerate(spreads, 1)}
        self.assertEqual(self.sent(states, 9.5), [0, 2, 3, 5, 7])

    def test_how_often_an_app_may_ask_for(self):
        self.assertEqual([events.seconds(x) for x in ("", "30", "1", "999", "9999999", "-3", "x")], [10, 30, 5, 60, 10, 10, 10])


class RouteTest(unittest.TestCase):
    def setUp(self):
        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.httpd.daemon_threads = True
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.zone = mock.Mock()
        self.zone.glance.side_effect = lambda: dict(self.state)
        self.state = {"playing": False, "position": 0, "title": "Ágætis"}
        for p in (mock.patch.object(player, "zone_for", return_value=self.zone), mock.patch.object(events, "LOOK", 0.01)):
            p.start()
            self.addCleanup(p.stop)

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()

    def listen(self):
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=5)
        c.request("GET", "/api/events?every=30", headers={"X-Wax-Client": "phone-0001"})
        return c, c.getresponse()

    def event(self, r) -> dict:
        line = r.readline()
        self.assertEqual(r.readline(), b"\n")
        return json.loads(line.removeprefix(b"data: "))

    def wait_for(self, n: int):
        for _ in range(300):
            if events._open == n:
                return
            threading.Event().wait(0.01)
        self.fail(f"{events._open} connections counted, not {n}")

    def test_the_state_then_each_change_until_the_app_hangs_up(self):
        c, r = self.listen()
        self.assertEqual((r.status, r.getheader("Content-Type")), (200, "text/event-stream; charset=utf-8"))
        self.assertEqual(self.event(r)["title"], "Ágætis")
        self.state["title"] = "Two"
        self.assertEqual(self.event(r)["title"], "Two")
        self.wait_for(1)
        r.close()
        c.close()
        for n in range(200):  # the server notices when it writes
            self.state["title"] = str(n)
            if not events._open:
                break
            threading.Event().wait(0.01)
        self.wait_for(0)

    def test_one_too_many_is_refused(self):
        with mock.patch.object(events, "MOST", 0):
            _, r = self.listen()
            self.assertEqual(r.status, 503)
        self.assertEqual(events._open, 0)


if __name__ == "__main__":
    unittest.main()
