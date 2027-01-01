"""The program that starts the server (server.py): its options, and what it does before it listens and after it was stopped. Nothing is started."""

import importlib.util
import io
import logging
import os
import signal
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

from server import bonjour, config, datafolder, door, handler, launch, libraries, serverlog, setup, start
from server.upnp import ssdp

ROOT = Path(__file__).parent.parent


def load():
    spec = importlib.util.spec_from_file_location("wax_server_program", ROOT / "server.py")
    program = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(program)
    return program


class Base(unittest.TestCase):
    def setUp(self):
        self.program = load()

    def patch(self, what, name, *args, **kw):
        p = mock.patch.object(what, name, *args, **kw)
        made = p.start()
        self.addCleanup(p.stop)
        return made


class OptionsTest(Base):
    def test_options_become_settings_and_none_of_them_nothing(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            self.program.apply_args(self.program.parse_args([]))
            self.assertEqual(dict(os.environ), {})
            self.program.apply_args(self.program.parse_args(["--music", "/m/../n", "--data", "d", "--port", "8790", "--offline"]))
            self.assertEqual(dict(os.environ), {"MUSIC_DIR": "/n", "DATA_DIR": os.path.abspath("d"), "HTTP_PORT": "8790", "METADATA_ONLINE": "0"})

    def test_the_address_on_the_home_network(self):
        for found, said in ((["192.168.1.7", "10.0.0.2"], "192.168.1.7"), (["127.0.0.1"], "")):
            with mock.patch.object(ssdp, "lan_ips", return_value=found):
                self.assertEqual(self.program.lan_ip(), said)

    def test_more_files_are_asked_for_when_there_are_few(self):
        import resource

        endless = resource.RLIM_INFINITY
        for now, most, want in ((256, endless, (1024, endless)), (256, 512, (512, 512)), (256, 4096, (1024, 4096)), (2048, endless, None)):
            with mock.patch.object(resource, "getrlimit", return_value=(now, most)), mock.patch.object(resource, "setrlimit") as put:
                self.program._more_files()
            self.assertEqual(put.call_args.args[1] if put.called else None, want, (now, most))
        with mock.patch.object(resource, "getrlimit", side_effect=OSError()), mock.patch.object(resource, "setrlimit") as put:
            self.program._more_files()
        put.assert_not_called()

    def test_the_log_gets_one_handler(self):
        log = logging.getLogger("wax-player")
        with mock.patch.object(log, "handlers", []), mock.patch.object(log, "propagate", True), mock.patch.object(log, "level", log.level):
            out = io.StringIO()
            with redirect_stdout(out):
                self.program._say_in_the_log()
                self.program._say_in_the_log()
                log.info("told")
            self.assertEqual((len(log.handlers), out.getvalue(), log.propagate), (1, "  told\n", False))


class MainTest(Base):
    def setUp(self):
        super().setUp()
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        self.did = mock.Mock()
        for where, names in (
            (datafolder, ("wait", "place")),
            (serverlog, ("start",)),
            (start, ("data", "begin", "end")),
            (door, ("start", "stop")),
            (bonjour, ("start", "stop")),
            (launch, ("ready",)),
        ):
            for name in names:
                self.patch(where, name, getattr(self.did, f"{where.__name__.split('.')[-1]}_{name}"))
        self.signals = self.patch(signal, "signal")
        self.server = self.patch(handler, "Server")
        self.server.return_value.serve_forever.side_effect = KeyboardInterrupt
        self.patch(self.program, "_more_files")
        self.patch(self.program, "_say_in_the_log")
        self.ip = self.patch(self.program, "lan_ip", return_value="192.168.1.7")
        self.which = self.patch(self.program.shutil, "which", return_value="/bin/it")
        self.needed = self.patch(setup, "needed", return_value=False)
        self.patch(libraries, "roots", return_value=[mock.Mock(display="/music/a"), mock.Mock(display="/music/b")])
        self.patch(config, "HTTP_PORT", 8799)
        self.patch(config, "VERSION", "9.9.9")

    def run_main(self, argv=()):
        out = io.StringIO()
        with redirect_stdout(out):
            self.program.main(list(argv))
        return out.getvalue()

    def did_what(self):
        return [c[0] for c in self.did.mock_calls if c[0] != "datafolder_place"]

    def test_the_version_and_nothing_else(self):
        self.assertEqual(self.run_main(["--version"]), "wax-player 9.9.9\n")
        self.assertEqual(self.did_what(), [])
        self.signals.assert_not_called()
        self.server.assert_not_called()

    def test_without_ffmpeg_it_says_so_and_starts_nothing(self):
        self.which.side_effect = lambda path: None
        with self.assertRaises(SystemExit) as end:
            self.run_main()
        self.assertEqual(end.exception.code, 1)
        self.assertNotIn("start_data", self.did_what())
        self.which.side_effect = lambda path: None if path == config.FFPROBE else "/bin/it"
        out = io.StringIO()
        with redirect_stdout(out), self.assertRaises(SystemExit):
            self.program.main([])
        self.assertIn("needs ffprobe (part of FFmpeg)", out.getvalue())

    def test_a_port_that_is_taken(self):
        self.server.side_effect = OSError(48, "Address already in use")
        out = io.StringIO()
        with redirect_stdout(out), self.assertRaises(SystemExit) as end:
            self.program.main([])
        self.assertEqual(end.exception.code, 1)
        self.assertIn("cannot listen on port 8799: Address already in use", out.getvalue())
        self.assertNotIn("launch_ready", self.did_what())

    def test_from_start_to_stop(self):
        said = self.run_main()
        order = "datafolder_wait serverlog_start start_data start_begin door_start bonjour_start launch_ready start_end door_stop bonjour_stop"
        self.assertEqual(self.did_what(), order.split())
        self.assertEqual(self.server.call_args.args[0], ("0.0.0.0", 8799))
        self.assertIn("library: /music/a, /music/b", said)
        self.assertIn("(on your network: http://192.168.1.7:8799)", said)
        self.assertTrue(said.endswith("stopped\n"))
        stop = self.program._stop
        self.assertEqual([c.args[1] for c in self.signals.call_args_list], [stop, signal.SIG_DFL, stop])
        with self.assertRaises(KeyboardInterrupt):
            stop(signal.SIGTERM, None)

    def test_asked_to_stop_twice_it_still_closes_its_doors(self):
        self.did.start_end.side_effect = KeyboardInterrupt
        self.needed.return_value = True
        self.ip.return_value = ""
        said = self.run_main()
        self.assertEqual(self.did_what()[-3:], ["start_end", "door_stop", "bonjour_stop"])
        self.assertIn("not set up yet", said)
        self.assertNotIn("on your network", said)


if __name__ == "__main__":
    unittest.main()
