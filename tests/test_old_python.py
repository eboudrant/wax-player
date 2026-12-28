"""Started with a Python that is too old, server.py says so in one sentence, and not with an error of its first modern line."""

import ast
import contextlib
import importlib.util
import io
import sys
import tomllib
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parent.parent


def entry_point():
    spec = importlib.util.spec_from_file_location("wax_entry_point", ROOT / "server.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class OldPython(unittest.TestCase):
    def started_with(self, version: tuple) -> tuple:
        """What it says, and the code it ends with (None: it went on)."""
        said, app = io.StringIO(), entry_point()
        with mock.patch.object(sys, "version_info", version), contextlib.redirect_stderr(said):
            try:
                app._right_python()
            except SystemExit as e:
                return said.getvalue(), e.code
        return said.getvalue(), None

    def test_it_names_the_version_that_is_needed_and_the_one_it_has(self):
        said, code = self.started_with((3, 9, 6, "final", 0))
        self.assertIn("wax-player needs Python 3.12 or later, and this is Python 3.9.6", said)
        self.assertIn(sys.executable, said)
        self.assertEqual(code, 1)

    def test_the_first_version_that_does_is_let_through(self):
        self.assertEqual(self.started_with((3, 11, 9, "final", 0))[1], 1)
        self.assertEqual(self.started_with((3, 12, 0, "final", 0)), ("", None))

    def test_it_is_said_before_anything_else(self):
        app = entry_point()
        with mock.patch.object(app, "_right_python", side_effect=SystemExit(1)), mock.patch.object(app, "parse_args") as read:
            self.assertRaises(SystemExit, app.main, [])
        read.assert_not_called()

    def test_an_old_python_can_read_the_file(self):
        ast.parse((ROOT / "server.py").read_text(encoding="utf-8"), feature_version=(3, 7))

    def test_it_is_the_version_of_the_project(self):
        project = tomllib.loads((ROOT / "pyproject.toml").read_text(encoding="utf-8"))["project"]
        self.assertEqual(project["requires-python"], ">=" + ".".join(map(str, entry_point().NEEDS)))


if __name__ == "__main__":
    unittest.main()
